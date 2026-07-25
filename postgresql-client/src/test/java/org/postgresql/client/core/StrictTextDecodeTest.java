package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * End-to-end (mock server) proof of fail-loudly charset decoding (N1.19): a text column whose
 * bytes are not valid session-encoding text raises a PgException from getString instead of
 * silently substituting U+FFFD, and the connection stays usable afterwards. No Docker.
 */
class StrictTextDecodeTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
    }

    private static CoreConnection connect(MockServer server) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config(), HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config(), startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void invalidUtf8InTextColumnFailsLoudly() {
        // The row declares a text-format column, but its value bytes are not valid UTF-8
        // (0xC3 opens a two-byte sequence; '(' is not a continuation byte) -- the shape of a
        // SQL_ASCII database holding legacy single-byte data behind a UTF8 session claim.
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("v"),
                        BackendWire.dataRowBinary(new byte[] {(byte) 0xC3, '('}),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT v FROM t")) {
            assertTrue(rs.next());
            PgException e =
                    assertThrows(PgException.class, () -> rs.currentRow().getString(1));
            assertTrue(e.getMessage().contains("UTF-8"), e.getMessage());
        }
    }

    @Test
    void connectionStaysUsableAfterADecodeFailure() {
        // The decode failure is client-side only: the wire is aligned, so draining the stream
        // and running the next query works.
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("v"),
                        BackendWire.dataRowBinary(new byte[] {(byte) 0xFF}),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT v FROM t")) {
            assertTrue(rs.next());
            assertThrows(PgException.class, () -> rs.currentRow().getString(1));
        }
        try (PgResultStream rs = connection.execute("SELECT v FROM t")) {
            assertTrue(rs.next());
        }
    }

    @Test
    void validNonAsciiUtf8TextColumnDecodes() {
        String value = "caf" + (char) 0xE9; // "cafe" with an accent; ASCII-only source (build gate)
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("v"),
                        BackendWire.dataRow(value),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT v FROM t")) {
            assertTrue(rs.next());
            assertEquals(value, rs.currentRow().getString(1));
        }
    }
}
