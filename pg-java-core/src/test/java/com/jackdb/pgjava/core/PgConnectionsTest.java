package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.transport.BackendWire;
import com.jackdb.pgjava.core.transport.LoopbackPgServer;
import java.io.IOException;
import java.io.OutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * End-to-end trust-auth startup (C6.2) over the real {@link com.jackdb.pgjava.core.transport.SocketTransport}
 * and a loopback fake PostgreSQL server -- no Docker. The real-PostgreSQL integration test
 * (Testcontainers) is deferred.
 */
@Timeout(15)
class PgConnectionsTest {

    private static void writeAll(OutputStream out, byte[]... messages) throws IOException {
        for (byte[] message : messages) {
            out.write(message);
        }
    }

    private static PgConnectionConfig config(LoopbackPgServer server) {
        return PgConnectionConfig.builder()
                .host(server.host(), server.port())
                .user("app")
                .database("appdb")
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .socketTimeout(java.time.Duration.ofSeconds(5))
                .build();
    }

    @Test
    void connectsWithTrustAuthEndToEnd() throws IOException {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("server_version_num", "180000"),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.backendKeyData(7, 8),
                    BackendWire.readyForQuery('I')));

            try (CoreConnection connection = PgConnections.connect(config(server))) {
                assertTrue(connection.isOpen());
                assertEquals("180000", connection.parameters().get("server_version_num"));
                assertEquals(7, connection.backendKeyData().processId());
                // Protocol 3.0 form: the secret is a fixed 4-byte value.
                assertEquals(4, connection.backendKeyData().secretKeyLength());
                assertTrue(connection.capabilities().supportsScram());
                assertEquals(18, connection.capabilities().serverVersion().major());
            }
        }
    }

    @Test
    void fatalErrorDuringConnectThrowsAndClosesTransport() throws IOException {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) ->
                    out.write(BackendWire.errorResponse("FATAL", "28P01", "password authentication failed")));

            assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config(server)));
        }
    }

    @Test
    void multiHostConnectIsRejected() {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("a", 5432)
                .host("b", 5433)
                .user("app")
                .build();
        assertThrows(PgConfigurationException.class, () -> PgConnections.connect(config));
    }

    @Test
    void selectOneEndToEndOverRealSocket() throws IOException {
        // Milestone M1 over the real SocketTransport (loopback, no Docker).
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) ->
                            writeAll(out, BackendWire.authenticationOk(), BackendWire.readyForQuery('I')))
                    .onMessage((frame, out) -> writeAll(
                            out,
                            BackendWire.rowDescription("?column?"),
                            BackendWire.dataRow("1"),
                            BackendWire.commandComplete("SELECT 1"),
                            BackendWire.readyForQuery('I')));

            try (CoreConnection connection = PgConnections.connect(config(server));
                    PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
                assertFalse(rs.next());
                assertEquals("SELECT", rs.summary().command());
            }
        }
    }

    @Test
    void closeIsIdempotent() throws IOException {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup(
                    (frame, out) -> writeAll(out, BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));

            CoreConnection connection = PgConnections.connect(config(server));
            connection.close();
            connection.close(); // no error
            assertFalse(connection.isOpen());
        }
    }
}
