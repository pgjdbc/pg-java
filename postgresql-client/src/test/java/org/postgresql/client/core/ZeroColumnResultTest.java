package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * {@code SELECT FROM t} is legal: its RowDescription declares no columns, and a DataRow with no
 * values still follows for every row. Those rows have to be counted, not trip over a missing
 * transient row.
 */
class ZeroColumnResultTest {

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static int drain(PgResultStream rs) {
        assertEquals(0, rs.metadata().columnCount());
        int rows = 0;
        while (rs.next()) {
            assertNotNull(rs.currentRow());
            rows++;
        }
        return rows;
    }

    @Test
    void simpleProtocolCountsZeroColumnRows() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription(),
                        BackendWire.dataRow(),
                        BackendWire.dataRow(),
                        BackendWire.commandComplete("SELECT 2"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT FROM generate_series(1, 2)")) {
            assertEquals(2, drain(rs));
        }
        assertFalse(connection.isBroken());
        try (PgResultStream rs = connection.execute("SELECT FROM generate_series(1, 2)")) {
            assertEquals(2, drain(rs), "the connection is idle again");
        }
    }

    @Test
    void extendedProtocolCountsZeroColumnRows() {
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (f.type() == 'S') {
                s.send(
                        BackendWire.parseComplete(),
                        BackendWire.bindComplete(),
                        BackendWire.rowDescription(),
                        BackendWire.dataRow(),
                        BackendWire.dataRow(),
                        BackendWire.dataRow(),
                        BackendWire.commandComplete("SELECT 3"),
                        BackendWire.readyForQuery('I'));
            }
        });
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT FROM generate_series(1, $1)", List.of(3))) {
            assertEquals(3, drain(rs));
        }
        assertTrue(connection.isOpen());
        assertFalse(connection.isBroken());
    }
}
