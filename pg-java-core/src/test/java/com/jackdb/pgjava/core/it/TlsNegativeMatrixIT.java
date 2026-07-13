package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.PgConfigurationException;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.PgTlsException;
import com.jackdb.pgjava.core.Secret;
import com.jackdb.pgjava.core.SslConfig;
import com.jackdb.pgjava.core.SslMode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * The TLS negative matrix (N1.18) plus the mutual-TLS end-to-end coverage deferred from N2.5
 * (ADR-0009, ADR-0003): the failure modes {@code TlsIT} does not reach. Three containers serve
 * the matrix: the shared {@link AbstractTlsPostgresIT} container (CRL, SNI, protocol pinning,
 * and the custom context/factory hooks), one with an already-expired server certificate, and
 * one that demands a client certificate ({@code pg_hba.conf} {@code hostssl ... cert} with
 * {@code ssl_ca_file}). The specialized containers start lazily (holder classes) so a skipped
 * suite never pays for them.
 *
 * <p>Assertions follow {@code TlsIT}: verification failures must surface as
 * {@link PgTlsException} before any credentials flow, positive paths are confirmed from the
 * server's own {@code pg_stat_ssl} view, and where TLS 1.3 makes the server's rejection timing
 * nondeterministic (a wrong client certificate is refused after the client's handshake already
 * completed) the test pins only the invariant that no usable session is ever produced.
 */
@Timeout(180)
class TlsNegativeMatrixIT extends AbstractTlsPostgresIT {

    /** In-container directory holding the generated certificate material (as in the base class). */
    private static final String CERT_DIR = "/pgcerts";

    private static final String DEFAULT_IMAGE = "postgres:17";

    /** Passphrase protecting the encrypted client key baked into the client-cert image. */
    private static final String CLIENT_KEY_PASSPHRASE = "pg-java-client-key-pass";

    /**
     * The suite verifies encryption from the server's own {@code pg_stat_ssl} view (9.5+);
     * on older servers the whole class skips rather than weakening the check. The skip also
     * keeps the lazily-started specialized containers from ever being built there.
     */
    @BeforeAll
    static void requirePgStatSsl() {
        assumeServerAtLeast("pg_stat_ssl", 9, 5);
    }

    /** Whether the server reports the current backend's connection as TLS-encrypted. */
    private static boolean sessionIsEncrypted(CoreConnection connection) {
        try (PgResultStream rs = connection.execute("SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()")) {
            assertTrue(rs.next(), "pg_stat_ssl should report a row for the current backend");
            return Boolean.TRUE.equals(rs.currentRow().getBoolean(1));
        }
    }

    // ------------------------------------------------------------------
    // Specialized container plumbing (mirrors AbstractTlsPostgresIT)
    // ------------------------------------------------------------------

    /** Builds a derived TLS image running {@code certScript} at build time, returning its tag. */
    private static DockerImageName buildImage(String imageName, String certScript) {
        String baseImage = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, DEFAULT_IMAGE);
        return DockerImageName.parse(new ImageFromDockerfile(imageName, false)
                        .withDockerfileFromBuilder(builder ->
                                builder.from(baseImage).run(certScript).build())
                        .get())
                .asCompatibleSubstituteFor("postgres");
    }

    /** Copies a file out of {@code container} to a temporary host file for the client. */
    private static Path copyOut(PostgreSQLContainer<?> container, String containerPath, String prefix) {
        try {
            Path dest = Files.createTempFile(prefix, ".pem");
            container.copyFileFromContainer(containerPath, dest.toAbsolutePath().toString());
            dest.toFile().deleteOnExit();
            return dest;
        } catch (IOException e) {
            throw new UncheckedIOException("failed to copy " + containerPath + " out of the container", e);
        }
    }

    /** Runs a shell script inside {@code container} (as root), failing loudly on any error. */
    private static void execOrFail(PostgreSQLContainer<?> container, String script) {
        try {
            Container.ExecResult result = container.execInContainer("bash", "-ec", script);
            if (result.getExitCode() != 0) {
                throw new IllegalStateException("in-container script failed (exit " + result.getExitCode() + "): "
                        + result.getStdout() + result.getStderr());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("in-container script failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while running an in-container script", e);
        }
    }

    /** A connection config builder wired to {@code container} at {@code host}. */
    private static PgConnectionConfig.Builder containerConfig(PostgreSQLContainer<?> container, String host) {
        return PgConnectionConfig.builder()
                .host(host, container.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
                .user(container.getUsername())
                .password(container.getPassword())
                .database(container.getDatabaseName())
                .connectTimeout(Duration.ofSeconds(15))
                .socketTimeout(Duration.ofSeconds(30));
    }

    // ------------------------------------------------------------------
    // Expired server certificate
    // ------------------------------------------------------------------

    /**
     * Lazily-started container whose server certificate is already expired ({@code -days -1}
     * puts {@code notAfter} a day in the past) while the CA that signed it stays valid for a
     * century, isolating certificate-lifetime validation from chain trust.
     */
    private static final class ExpiredCert {

        static final PostgreSQLContainer<?> CONTAINER;
        static final Path CA;

        private static final String INIT_SCRIPT = "#!/bin/bash\n"
                + "set -e\n"
                + "cat >> \"$PGDATA/postgresql.conf\" <<EOF\n"
                + "ssl = on\n"
                + "ssl_cert_file = '" + CERT_DIR + "/server.crt'\n"
                + "ssl_key_file = '" + CERT_DIR + "/server.key'\n"
                + "EOF\n";

        static {
            String certScript = String.join(
                    " && ",
                    "set -eux",
                    "mkdir -p " + CERT_DIR,
                    "openssl req -new -x509 -nodes -newkey rsa:2048 -days 36500 -keyout " + CERT_DIR + "/ca.key -out "
                            + CERT_DIR + "/ca.crt -subj '/CN=pg-java-expired-it-ca'",
                    "openssl req -new -nodes -newkey rsa:2048 -keyout " + CERT_DIR + "/server.key -out " + CERT_DIR
                            + "/server.csr -subj '/CN=localhost'",
                    "printf 'subjectAltName=DNS:localhost\\nbasicConstraints=CA:FALSE\\nextendedKeyUsage=serverAuth\\n' > "
                            + CERT_DIR + "/server.ext",
                    "openssl x509 -req -in " + CERT_DIR + "/server.csr -CA " + CERT_DIR + "/ca.crt -CAkey " + CERT_DIR
                            + "/ca.key -CAcreateserial -days -1 -out " + CERT_DIR + "/server.crt -extfile " + CERT_DIR
                            + "/server.ext",
                    "chown postgres:postgres " + CERT_DIR + "/server.key " + CERT_DIR + "/server.crt",
                    "chmod 600 " + CERT_DIR + "/server.key");
            PostgreSQLContainer<?> container =
                    new PostgreSQLContainer<>(buildImage("pg-java-tls-expired-it", certScript));
            container.withCopyToContainer(
                    Transferable.of(INIT_SCRIPT, 0755), "/docker-entrypoint-initdb.d/01-enable-ssl.sh");
            container.start();
            CONTAINER = container;
            CA = copyOut(container, CERT_DIR + "/ca.crt", "pg-java-it-expired-ca");
        }
    }

    @Test
    void expiredServerCertFailsVerifyCaClosed() {
        PgConnectionConfig config = containerConfig(ExpiredCert.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(SslConfig.builder().rootCertFile(ExpiredCert.CA).build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    @Test
    void expiredServerCertFailsVerifyFullClosed() {
        // Even with a matching hostname, an out-of-validity certificate must be rejected.
        PgConnectionConfig config = containerConfig(ExpiredCert.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(SslConfig.builder().rootCertFile(ExpiredCert.CA).build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    @Test
    void expiredServerCertStillConnectsWithRequire() {
        // require encrypts without validating (libpq parity), so an expired certificate is
        // acceptable there; this control proves the verify-* failures above are validation.
        try (CoreConnection connection = PgConnections.connect(containerConfig(ExpiredCert.CONTAINER, "localhost")
                .sslMode(SslMode.REQUIRE)
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "sslmode=require must still encrypt against an expired server certificate");
        }
    }

    // ------------------------------------------------------------------
    // Mutual TLS (client certificates; the full IT deferred from N2.5)
    // ------------------------------------------------------------------

    /**
     * Lazily-started container demanding a client certificate: {@code ssl_ca_file} names a
     * dedicated client CA and {@code pg_hba.conf} allows host connections only via
     * {@code hostssl ... cert} (which implies {@code clientcert=verify-full}: the certificate
     * must chain to the client CA and its CN must equal the database user). The image bakes in
     * a valid client cert/key for the container's {@code test} user, an encrypted copy of the
     * key, and a "wrong" client cert issued by an unrelated CA with the same CN.
     */
    private static final class ClientCertAuth {

        static final PostgreSQLContainer<?> CONTAINER;
        static final Path SERVER_CA;
        static final Path CLIENT_CERT;
        static final Path CLIENT_KEY;
        static final Path CLIENT_KEY_ENCRYPTED;
        static final Path WRONG_CLIENT_CERT;
        static final Path WRONG_CLIENT_KEY;

        private static final String INIT_SCRIPT = "#!/bin/bash\n"
                + "set -e\n"
                + "cat >> \"$PGDATA/postgresql.conf\" <<EOF\n"
                + "ssl = on\n"
                + "ssl_cert_file = '" + CERT_DIR + "/server.crt'\n"
                + "ssl_key_file = '" + CERT_DIR + "/server.key'\n"
                + "ssl_ca_file = '" + CERT_DIR + "/client-ca.crt'\n"
                + "EOF\n"
                // Replace the entrypoint-written pg_hba wholesale: the local line keeps the
                // init phase working over the trust socket, and every TCP connection must
                // then present a client certificate whose CN is the database user.
                + "cat > \"$PGDATA/pg_hba.conf\" <<EOF\n"
                + "local all all trust\n"
                + "hostssl all all all cert\n"
                + "EOF\n";

        static {
            String certScript = String.join(
                    " && ",
                    "set -eux",
                    "mkdir -p " + CERT_DIR,
                    // Server side: CA + cert for CN=localhost, as in the shared harness.
                    "openssl req -new -x509 -nodes -newkey rsa:2048 -days 36500 -keyout " + CERT_DIR + "/ca.key -out "
                            + CERT_DIR + "/ca.crt -subj '/CN=pg-java-clientcert-it-ca'",
                    "openssl req -new -nodes -newkey rsa:2048 -keyout " + CERT_DIR + "/server.key -out " + CERT_DIR
                            + "/server.csr -subj '/CN=localhost'",
                    "printf 'subjectAltName=DNS:localhost\\nbasicConstraints=CA:FALSE\\nextendedKeyUsage=serverAuth\\n' > "
                            + CERT_DIR + "/server.ext",
                    "openssl x509 -req -in " + CERT_DIR + "/server.csr -CA " + CERT_DIR + "/ca.crt -CAkey " + CERT_DIR
                            + "/ca.key -CAcreateserial -days 36500 -out " + CERT_DIR + "/server.crt -extfile "
                            + CERT_DIR + "/server.ext",
                    // Client CA and a client certificate whose CN matches the container user
                    // ("test", the Testcontainers default), as cert auth requires.
                    "openssl req -new -x509 -nodes -newkey rsa:2048 -days 36500 -keyout " + CERT_DIR
                            + "/client-ca.key -out " + CERT_DIR + "/client-ca.crt -subj '/CN=pg-java-client-ca'",
                    "openssl req -new -nodes -newkey rsa:2048 -keyout " + CERT_DIR + "/client.key -out " + CERT_DIR
                            + "/client.csr -subj '/CN=test'",
                    "openssl x509 -req -in " + CERT_DIR + "/client.csr -CA " + CERT_DIR + "/client-ca.crt -CAkey "
                            + CERT_DIR + "/client-ca.key -CAcreateserial -days 36500 -out " + CERT_DIR + "/client.crt",
                    // An encrypted (PBES2) copy of the client key for the sslpassword path.
                    "openssl pkcs8 -topk8 -v2 aes-256-cbc -in " + CERT_DIR + "/client.key -out " + CERT_DIR
                            + "/client-enc.key -passout pass:" + CLIENT_KEY_PASSPHRASE,
                    // A "wrong" client certificate: same CN=test but issued by an unrelated CA
                    // the server does not trust, so the TLS-level verification must reject it.
                    "openssl req -new -x509 -nodes -newkey rsa:2048 -days 36500 -keyout " + CERT_DIR
                            + "/wrong-ca.key -out " + CERT_DIR + "/wrong-ca.crt -subj '/CN=pg-java-wrong-client-ca'",
                    "openssl req -new -nodes -newkey rsa:2048 -keyout " + CERT_DIR + "/wrong-client.key -out "
                            + CERT_DIR + "/wrong-client.csr -subj '/CN=test'",
                    "openssl x509 -req -in " + CERT_DIR + "/wrong-client.csr -CA " + CERT_DIR + "/wrong-ca.crt -CAkey "
                            + CERT_DIR + "/wrong-ca.key -CAcreateserial -days 36500 -out " + CERT_DIR
                            + "/wrong-client.crt",
                    "chown postgres:postgres " + CERT_DIR + "/server.key " + CERT_DIR + "/server.crt",
                    "chmod 600 " + CERT_DIR + "/server.key");
            PostgreSQLContainer<?> container =
                    new PostgreSQLContainer<>(buildImage("pg-java-tls-clientcert-it", certScript));
            // The client certificate CN baked into the image must equal the database user.
            container.withUsername("test");
            container.withCopyToContainer(
                    Transferable.of(INIT_SCRIPT, 0755), "/docker-entrypoint-initdb.d/01-enable-ssl.sh");
            container.start();
            CONTAINER = container;
            SERVER_CA = copyOut(container, CERT_DIR + "/ca.crt", "pg-java-it-clientcert-ca");
            CLIENT_CERT = copyOut(container, CERT_DIR + "/client.crt", "pg-java-it-client-cert");
            CLIENT_KEY = copyOut(container, CERT_DIR + "/client.key", "pg-java-it-client-key");
            CLIENT_KEY_ENCRYPTED = copyOut(container, CERT_DIR + "/client-enc.key", "pg-java-it-client-enc-key");
            WRONG_CLIENT_CERT = copyOut(container, CERT_DIR + "/wrong-client.crt", "pg-java-it-wrong-client-cert");
            WRONG_CLIENT_KEY = copyOut(container, CERT_DIR + "/wrong-client.key", "pg-java-it-wrong-client-key");
        }
    }

    @Test
    void mutualTlsWithValidClientCertConnects() {
        try (CoreConnection connection = PgConnections.connect(containerConfig(ClientCertAuth.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(ClientCertAuth.SERVER_CA)
                        .certFile(ClientCertAuth.CLIENT_CERT)
                        .keyFile(ClientCertAuth.CLIENT_KEY)
                        .build())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "cert auth with a valid client certificate must encrypt");
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void mutualTlsWithEncryptedClientKeyConnects() {
        try (CoreConnection connection = PgConnections.connect(containerConfig(ClientCertAuth.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(ClientCertAuth.SERVER_CA)
                        .certFile(ClientCertAuth.CLIENT_CERT)
                        .keyFile(ClientCertAuth.CLIENT_KEY_ENCRYPTED)
                        .keyPassword(Secret.copyOf(CLIENT_KEY_PASSPHRASE))
                        .build())
                .build())) {
            assertTrue(
                    sessionIsEncrypted(connection),
                    "cert auth with an encrypted client key and the right passphrase must encrypt");
        }
    }

    @Test
    void mutualTlsWithEncryptedClientKeyAndWrongPassphraseFailsClosed() {
        PgConnectionConfig config = containerConfig(ClientCertAuth.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(ClientCertAuth.SERVER_CA)
                        .certFile(ClientCertAuth.CLIENT_CERT)
                        .keyFile(ClientCertAuth.CLIENT_KEY_ENCRYPTED)
                        .keyPassword(Secret.copyOf("not-the-passphrase"))
                        .build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    @Test
    void mutualTlsWithoutClientCertFailsClosed() {
        // The TLS handshake itself completes (the server requests but does not require a
        // certificate at the TLS layer); cert auth then refuses the connection with a class-28
        // FATAL, which must surface as an authentication failure, never a usable session.
        PgConnectionConfig config = containerConfig(ClientCertAuth.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(ClientCertAuth.SERVER_CA)
                        .build())
                .build();
        assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));
    }

    @Test
    void mutualTlsWithWrongClientCertFailsClosed() {
        // A client certificate from an untrusted CA is rejected by the server's TLS-level
        // verification. Under TLS 1.3 the client's handshake may have already completed when
        // the server's alert arrives, so the failure can surface as either a handshake error
        // or a connection error; the invariant is that no session is ever produced.
        PgConnectionConfig config = containerConfig(ClientCertAuth.CONTAINER, "localhost")
                .sslMode(SslMode.VERIFY_FULL)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(ClientCertAuth.SERVER_CA)
                        .certFile(ClientCertAuth.WRONG_CLIENT_CERT)
                        .keyFile(ClientCertAuth.WRONG_CLIENT_KEY)
                        .build())
                .build();
        assertThrows(PgException.class, () -> PgConnections.connect(config));
    }

    // ------------------------------------------------------------------
    // Certificate revocation (sslcrl / SslConfig.crlFile)
    // ------------------------------------------------------------------

    /**
     * CRLs generated inside the shared TLS container with its own CA key: one empty (control)
     * and one revoking the server certificate. Lazy so only the CRL tests pay the exec cost.
     */
    private static final class Crls {

        static final Path EMPTY;
        static final Path REVOKED;

        private static final String CRL_DIR = "/tmp/pg-java-crl";

        private static final String SETUP = "mkdir -p " + CRL_DIR + "\n"
                + "cd " + CRL_DIR + "\n"
                + "printf '[ca]\\ndefault_ca = pgjava\\n[pgjava]\\ndatabase = " + CRL_DIR + "/index.txt\\n"
                + "crlnumber = " + CRL_DIR + "/crlnumber\\ndefault_md = sha256\\ndefault_crl_days = 36500\\n'"
                + " > ca.cnf\n"
                + "touch index.txt index.txt.attr\n"
                + "echo 01 > crlnumber\n"
                + "openssl ca -config ca.cnf -cert " + CERT_DIR + "/ca.crt -keyfile " + CERT_DIR + "/ca.key"
                + " -gencrl -out empty.crl\n";

        private static final String REVOKE = "cd " + CRL_DIR + "\n"
                + "openssl ca -config ca.cnf -cert " + CERT_DIR + "/ca.crt -keyfile " + CERT_DIR + "/ca.key"
                + " -revoke " + CERT_DIR + "/server.crt\n"
                + "openssl ca -config ca.cnf -cert " + CERT_DIR + "/ca.crt -keyfile " + CERT_DIR + "/ca.key"
                + " -gencrl -out revoked.crl\n";

        static {
            execOrFail(POSTGRES, SETUP);
            EMPTY = copyOut(POSTGRES, CRL_DIR + "/empty.crl", "pg-java-it-empty-crl");
            execOrFail(POSTGRES, REVOKE);
            REVOKED = copyOut(POSTGRES, CRL_DIR + "/revoked.crl", "pg-java-it-revoked-crl");
        }
    }

    @Test
    void revokedServerCertFailsClosedWithCrl() {
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(CA_CERT)
                        .crlFile(Crls.REVOKED)
                        .build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    @Test
    void emptyCrlStillConnects() {
        // Control for the revocation test: with revocation checking active but nothing
        // revoked, verify-ca must still connect -- proving the failure above is the
        // revocation itself, not the CRL plumbing failing everything closed.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(SslConfig.builder()
                        .rootCertFile(CA_CERT)
                        .crlFile(Crls.EMPTY)
                        .build())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "an empty CRL must not block a valid server certificate");
        }
    }

    @Test
    void crlWithoutRootCertIsRejected() {
        // sslcrl without sslrootcert is a configuration error (matches libpq's pairing).
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.VERIFY_CA)
                .sslConfig(SslConfig.builder().crlFile(Crls.EMPTY).build())
                .build();
        assertThrows(PgConfigurationException.class, () -> PgConnections.connect(config));
    }

    // ------------------------------------------------------------------
    // SNI and the custom SSLSocketFactory hook
    // ------------------------------------------------------------------

    /**
     * A delegating {@link SSLSocketFactory} that records every socket it creates: proves the
     * {@code SslConfig.sslSocketFactory} hook is actually used for the handshake and gives the
     * test a seam to observe the {@code SSLParameters} (SNI) applied to the real socket.
     */
    private static final class RecordingSslSocketFactory extends SSLSocketFactory {

        private final SSLSocketFactory delegate;
        final List<SSLSocket> sockets = new CopyOnWriteArrayList<>();

        RecordingSslSocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        private Socket record(Socket socket) {
            sockets.add((SSLSocket) socket);
            return socket;
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return record(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return record(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return record(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return record(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return record(delegate.createSocket(address, port, localAddress, localPort));
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }
    }

    /** An all-trusting trust manager for encrypt-only test contexts (mirrors sslmode=require). */
    private static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
            // encrypt-only test context: do not validate
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // encrypt-only test context: do not validate
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };

    private static SSLContext contextWith(TrustManager trustManager) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {trustManager}, null);
        return context;
    }

    @Test
    void sniSentByDefaultMatchesConnectHost() throws Exception {
        RecordingSslSocketFactory factory =
                new RecordingSslSocketFactory(contextWith(TRUST_ALL).getSocketFactory());
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder().sslSocketFactory(factory).build())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "the recording factory must still yield an encrypted session");
            assertEquals(1, factory.sockets.size(), "the custom SSLSocketFactory must be used for the handshake");
            List<SNIServerName> names =
                    factory.sockets.get(0).getSSLParameters().getServerNames();
            assertNotNull(names, "SNI server names must be set by default");
            assertEquals(
                    List.of(new SNIHostName("localhost")), names, "the SNI server name must match the connect host");
        }
    }

    @Test
    void sniDisabledSendsNoServerName() throws Exception {
        RecordingSslSocketFactory factory =
                new RecordingSslSocketFactory(contextWith(TRUST_ALL).getSocketFactory());
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(
                        SslConfig.builder().sni(false).sslSocketFactory(factory).build())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "sni=false must not prevent the TLS session");
            assertEquals(1, factory.sockets.size(), "the custom SSLSocketFactory must be used for the handshake");
            List<SNIServerName> names =
                    factory.sockets.get(0).getSSLParameters().getServerNames();
            assertTrue(names == null || names.isEmpty(), "sni=false must not send an SNI server name");
        }
    }

    @Test
    void rejectingSslSocketFactoryFailsClosed() {
        // A factory failure during the upgrade must propagate as a TLS failure, proving the
        // hook sits on the handshake path and cannot be silently bypassed.
        SSLSocketFactory rejecting = new SSLSocketFactory() {
            @Override
            public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
                throw new IOException("rejected by the test SSLSocketFactory");
            }

            @Override
            public Socket createSocket(String host, int port) throws IOException {
                throw new IOException("rejected by the test SSLSocketFactory");
            }

            @Override
            public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
                throw new IOException("rejected by the test SSLSocketFactory");
            }

            @Override
            public Socket createSocket(InetAddress host, int port) throws IOException {
                throw new IOException("rejected by the test SSLSocketFactory");
            }

            @Override
            public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                    throws IOException {
                throw new IOException("rejected by the test SSLSocketFactory");
            }

            @Override
            public String[] getDefaultCipherSuites() {
                return new String[0];
            }

            @Override
            public String[] getSupportedCipherSuites() {
                return new String[0];
            }
        };
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder().sslSocketFactory(rejecting).build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    // ------------------------------------------------------------------
    // Custom SSLContext hook
    // ------------------------------------------------------------------

    @Test
    void customSslContextIsUsedForTheHandshake() throws Exception {
        AtomicInteger serverChecks = new AtomicInteger();
        SSLContext counting = contextWith(new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
                // not called for a client-side context
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
                serverChecks.incrementAndGet();
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        });
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder().sslContext(counting).build())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "the custom SSLContext must still yield an encrypted session");
            assertTrue(
                    serverChecks.get() >= 1, "the custom SSLContext's trust manager must have validated the handshake");
        }
    }

    @Test
    void rejectingCustomSslContextFailsClosed() throws Exception {
        SSLContext rejecting = contextWith(new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("rejected by the test trust manager");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("rejected by the test trust manager");
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        });
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder().sslContext(rejecting).build())
                .build();
        assertThrows(PgTlsException.class, () -> PgConnections.connect(config));
    }

    // ------------------------------------------------------------------
    // TLS protocol version pinning
    // ------------------------------------------------------------------

    @Test
    void protocolPinnedToTls12IsHonored() {
        // Every server in the CI matrix supports TLSv1.2; pinning both bounds to it makes the
        // negotiated protocol deterministic and observable from the server's pg_stat_ssl view.
        try (CoreConnection connection = PgConnections.connect(connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder()
                        .minProtocolVersion("TLSv1.2")
                        .maxProtocolVersion("TLSv1.2")
                        .build())
                .build())) {
            assertTrue(sessionIsEncrypted(connection), "the pinned session must still be encrypted");
            try (PgResultStream rs =
                    connection.execute("SELECT version FROM pg_stat_ssl WHERE pid = pg_backend_pid()")) {
                assertTrue(rs.next(), "pg_stat_ssl should report a row for the current backend");
                assertEquals(
                        "TLSv1.2",
                        rs.currentRow().getString(1),
                        "pinning min and max to TLSv1.2 must negotiate exactly TLSv1.2");
            }
        }
    }

    @Test
    void impossibleProtocolRangeFailsClosed() {
        // min above max can never negotiate anything; it must be rejected as configuration,
        // not silently widened to whatever the JDK would otherwise offer.
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder()
                        .minProtocolVersion("TLSv1.3")
                        .maxProtocolVersion("TLSv1.2")
                        .build())
                .build();
        assertThrows(PgConfigurationException.class, () -> PgConnections.connect(config));
    }

    @Test
    void unknownProtocolVersionIsRejected() {
        PgConnectionConfig config = connectionConfig("localhost")
                .sslMode(SslMode.REQUIRE)
                .sslConfig(SslConfig.builder().minProtocolVersion("TLSv9.9").build())
                .build();
        assertThrows(PgConfigurationException.class, () -> PgConnections.connect(config));
    }
}
