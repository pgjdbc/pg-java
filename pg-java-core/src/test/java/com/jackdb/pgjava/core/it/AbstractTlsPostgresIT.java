package com.jackdb.pgjava.core.it;

import com.jackdb.pgjava.core.PgConnectionConfig;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for TLS integration tests (ADR-0009, ADR-0003). The stock PostgreSQL image
 * serves plaintext only, so {@link AbstractPostgresIT} cannot exercise the TLS spectrum;
 * this base instead builds a one-off image that generates a CA, a server certificate, and
 * an unrelated "wrong" CA at image-build time, then enables {@code ssl=on} via an init
 * script before the server starts.
 *
 * <p>The server certificate is issued for {@code CN=localhost} with {@code subjectAltName=
 * DNS:localhost} only (no IP SAN). That single fact drives the whole verify-full matrix:
 * connecting by {@code localhost} matches the SAN, while connecting by {@code 127.0.0.1}
 * does not, giving a deterministic hostname-mismatch case without a second certificate.
 *
 * <p>Like {@link AbstractPostgresIT}, a single container is shared across the JVM and torn
 * down by the Testcontainers Ryuk reaper. The image defaults to {@code postgres:17} and
 * honors the same {@code pg.it.image} system property so the CI version matrix applies here
 * too. These tests assume a local Docker where published ports are reachable on
 * {@code localhost}/{@code 127.0.0.1}, which is how the rest of the IT suite already runs.
 */
public abstract class AbstractTlsPostgresIT {

    /** In-container directory holding the generated certificate material. */
    private static final String CERT_DIR = "/pgcerts";

    private static final String DEFAULT_IMAGE = "postgres:17";

    /** The shared TLS-enabled container, started once for the JVM. */
    protected static final PostgreSQLContainer<?> POSTGRES;

    /** Host file holding the CA that signed the server certificate (trusted root). */
    protected static final Path CA_CERT;

    /** Host file holding an unrelated CA the server certificate does NOT chain to. */
    protected static final Path WRONG_CA_CERT;

    static {
        POSTGRES = startSharedContainer();
        CA_CERT = copyOut("ca.crt", "pg-java-it-ca");
        WRONG_CA_CERT = copyOut("wrong-ca.crt", "pg-java-it-wrong-ca");
    }

    private static PostgreSQLContainer<?> startSharedContainer() {
        String baseImage = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, DEFAULT_IMAGE);
        // PostgreSQLContainer has no Future-image constructor, so build the derived image first
        // and feed its tag in, marked compatible so the postgres-image assertion is satisfied.
        DockerImageName tlsImage =
                DockerImageName.parse(buildTlsImage(baseImage)).asCompatibleSubstituteFor("postgres");
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>(tlsImage);
        // Force scram-sha-256 host auth so channelBinding can exercise SCRAM PLUS. Pre-10
        // servers have no SCRAM (initdb would reject the option), so they keep the image's
        // md5 default and the SCRAM-dependent tests skip themselves.
        if (AbstractPostgresIT.serverVersion().atLeastMajor(10)) {
            container.withEnv("POSTGRES_INITDB_ARGS", "--auth-host=scram-sha-256");
        }
        container.withCopyToContainer(
                Transferable.of(ENABLE_SSL_SCRIPT, 0755), "/docker-entrypoint-initdb.d/01-enable-ssl.sh");
        container.start();
        return container;
    }

    /**
     * Init script (run by the entrypoint after initdb, over the local trust socket) that turns
     * TLS on in a form the server understands: 9.2+ takes the certificate paths as GUCs, while
     * older servers only load {@code server.crt}/{@code server.key} from the data directory.
     * Config appended during the init phase survives the entrypoint's restart into the real
     * server, which is why this replaces the previous {@code ALTER SYSTEM} approach (9.4+ only).
     */
    private static final String ENABLE_SSL_SCRIPT = "#!/bin/bash\n"
            + "set -e\n"
            + "vnum=$(psql -At --username \"$POSTGRES_USER\" --dbname \"$POSTGRES_DB\""
            + " -c 'SHOW server_version_num')\n"
            + "if [ \"$vnum\" -ge 90200 ]; then\n"
            + "    cat >> \"$PGDATA/postgresql.conf\" <<EOF\n"
            + "ssl = on\n"
            + "ssl_cert_file = '" + CERT_DIR + "/server.crt'\n"
            + "ssl_key_file = '" + CERT_DIR + "/server.key'\n"
            + "EOF\n"
            + "else\n"
            + "    cp " + CERT_DIR + "/server.crt \"$PGDATA/server.crt\"\n"
            + "    cp " + CERT_DIR + "/server.key \"$PGDATA/server.key\"\n"
            + "    chown postgres:postgres \"$PGDATA/server.key\" 2>/dev/null || true\n"
            + "    chmod 600 \"$PGDATA/server.key\"\n"
            + "    echo 'ssl = on' >> \"$PGDATA/postgresql.conf\"\n"
            + "fi\n";

    /**
     * Builds a derived image that generates the certificate material with openssl (present in
     * the base image) and writes an init script enabling TLS, returning the built image tag.
     * Cert generation happens at build time so the private key can be chowned to the postgres
     * user and locked to 0600, which the server requires before it will load it.
     */
    private static String buildTlsImage(String baseImage) {
        String certScript = String.join(
                " && ",
                "set -eux",
                "mkdir -p " + CERT_DIR,
                "openssl req -new -x509 -nodes -newkey rsa:2048 -days 3650" + " -keyout " + CERT_DIR + "/ca.key -out "
                        + CERT_DIR + "/ca.crt -subj '/CN=pg-java-test-ca'",
                "openssl req -new -nodes -newkey rsa:2048" + " -keyout " + CERT_DIR + "/server.key -out " + CERT_DIR
                        + "/server.csr -subj '/CN=localhost'",
                "printf 'subjectAltName=DNS:localhost\\nbasicConstraints=CA:FALSE\\nextendedKeyUsage=serverAuth\\n' > "
                        + CERT_DIR + "/server.ext",
                "openssl x509 -req -in " + CERT_DIR + "/server.csr -CA " + CERT_DIR + "/ca.crt -CAkey " + CERT_DIR
                        + "/ca.key -CAcreateserial -days 3650 -out " + CERT_DIR + "/server.crt -extfile " + CERT_DIR
                        + "/server.ext",
                "openssl req -new -x509 -nodes -newkey rsa:2048 -days 3650"
                        + " -keyout " + CERT_DIR + "/wrong-ca.key -out " + CERT_DIR
                        + "/wrong-ca.crt -subj '/CN=pg-java-wrong-ca'",
                "chown postgres:postgres " + CERT_DIR + "/server.key " + CERT_DIR + "/server.crt",
                "chmod 600 " + CERT_DIR + "/server.key");
        // get() builds the image and returns its tag; LazyFuture wraps any failure unchecked.
        return new ImageFromDockerfile("pg-java-tls-it", false)
                .withDockerfileFromBuilder(
                        builder -> builder.from(baseImage).run(certScript).build())
                .get();
    }

    /** Copies a generated cert out of the container to a temporary host file for the client. */
    private static Path copyOut(String name, String prefix) {
        try {
            Path dest = Files.createTempFile(prefix, ".crt");
            POSTGRES.copyFileFromContainer(
                    CERT_DIR + "/" + name, dest.toAbsolutePath().toString());
            dest.toFile().deleteOnExit();
            return dest;
        } catch (IOException e) {
            throw new UncheckedIOException("failed to copy " + name + " out of the container", e);
        }
    }

    /**
     * A connection config builder wired to the shared TLS container at {@code host} (use
     * {@code localhost} to match the certificate SAN, {@code 127.0.0.1} to violate it). The
     * caller sets the {@code sslMode}/{@code sslConfig}/{@code channelBinding} under test.
     */
    protected static PgConnectionConfig.Builder connectionConfig(String host) {
        return PgConnectionConfig.builder()
                .host(host, POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
                .user(POSTGRES.getUsername())
                .password(POSTGRES.getPassword())
                .database(POSTGRES.getDatabaseName())
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
    }

    /**
     * The container's PostgreSQL major version, probed once via the plain shared container
     * (both containers run the same image). Lets version-gated tests skip on older servers in
     * the CI version matrix (for example direct TLS, which needs PG17+) instead of failing.
     */
    protected static int serverMajorVersion() {
        return AbstractPostgresIT.serverVersion().major();
    }

    /** Skips the calling test (JUnit assumption) when the server predates major {@code major}. */
    protected static void assumeServerAtLeast(String feature, int major) {
        AbstractPostgresIT.assumeServerAtLeast(feature, major);
    }

    /** Skips the calling test (JUnit assumption) when the server predates {@code major.minor}. */
    protected static void assumeServerAtLeast(String feature, int major, int minor) {
        AbstractPostgresIT.assumeServerAtLeast(feature, major, minor);
    }
}
