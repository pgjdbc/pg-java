package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Direct TLS has no SSLRequest exchange, so the server selecting the {@code postgresql} ALPN
 * protocol is the only confirmation that it speaks PostgreSQL on this connection.
 */
@Timeout(30)
class DirectTlsAlpnTest {

    @TempDir
    Path dir;

    private SSLContext serverContext() throws Exception {
        SslConfig material = SslConfig.builder()
                .certFile(copy("/tls/test-client.crt"))
                .keyFile(copy("/tls/test-client.key"))
                .build();
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(SslMaterials.keyManagers(material), null, null);
        return context;
    }

    private Path copy(String resource) throws IOException {
        try (InputStream in = DirectTlsAlpnTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            return Files.write(dir.resolve(Path.of(resource).getFileName().toString()), in.readAllBytes());
        }
    }

    /** Accepts one connection, completes the handshake selecting {@code alpn} (none if null), then hangs up. */
    private static Thread serve(SSLServerSocket server, String alpn) {
        return Thread.ofVirtual().start(() -> {
            try (SSLSocket socket = (SSLSocket) server.accept()) {
                if (alpn != null) {
                    SSLParameters parameters = socket.getSSLParameters();
                    parameters.setApplicationProtocols(new String[] {alpn});
                    socket.setSSLParameters(parameters);
                }
                socket.startHandshake();
                socket.getInputStream().read();
            } catch (IOException e) {
                // the client gave up, which is what the refusing case expects
            }
        });
    }

    private static PgConnectionConfig config(int port) {
        return PgConnectionConfig.builder()
                .host("127.0.0.1", port)
                .user("app")
                .database("appdb")
                .sslMode(SslMode.REQUIRE)
                .sslNegotiation(SslNegotiation.DIRECT)
                .loginTimeout(Duration.ofSeconds(5))
                .build();
    }

    @Test
    void handshakeWithoutAlpnIsRefused() throws Exception {
        try (SSLServerSocket server = (SSLServerSocket)
                serverContext().getServerSocketFactory().createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread t = serve(server, null);
            PgException e = assertThrows(PgException.class, () -> PgConnections.connect(config(server.getLocalPort())));
            assertTrue(e.getMessage().contains("ALPN"), e.getMessage());
            t.join(5000);
        }
    }

    @Test
    void handshakeSelectingPostgresqlProceeds() throws Exception {
        try (SSLServerSocket server = (SSLServerSocket)
                serverContext().getServerSocketFactory().createServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread t = serve(server, "postgresql");
            // The fake server hangs up after reading the startup message, so the connect still
            // fails, but past the ALPN check.
            PgException e = assertThrows(PgException.class, () -> PgConnections.connect(config(server.getLocalPort())));
            assertFalse(String.valueOf(e.getMessage()).contains("ALPN"), e.getMessage());
            t.join(5000);
        }
    }
}
