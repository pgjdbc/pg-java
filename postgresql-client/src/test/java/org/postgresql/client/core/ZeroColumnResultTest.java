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

    /** Answers a statement Describe with {@code describe}, and an execute of it with {@code execute}. */
    private static MockServer preparedServer(byte[] describe, byte[]... execute) {
        boolean[] bound = {false};
        return new MockServer().onMessage((s, f) -> {
            if (f.type() == 'B') {
                bound[0] = true;
            } else if (f.type() == 'S') {
                if (bound[0]) {
                    s.send(BackendWire.concat(execute));
                } else {
                    s.send(
                            BackendWire.parseComplete(),
                            BackendWire.parameterDescription(),
                            describe,
                            BackendWire.readyForQuery('I'));
                }
                bound[0] = false;
            }
        });
    }

    @Test
    void namedPreparedStatementCountsZeroColumnRows() {
        // The named path skips the portal Describe and goes by what the statement Describe said; a
        // zero-column RowDescription there still means a row phase, unlike NoData.
        CoreConnection connection = connect(preparedServer(
                BackendWire.rowDescription(),
                BackendWire.bindComplete(),
                BackendWire.dataRow(),
                BackendWire.dataRow(),
                BackendWire.commandComplete("SELECT 2"),
                BackendWire.readyForQuery('I')));
        PgPreparedStatement statement = connection.prepare("SELECT FROM t");

        for (int i = 0; i < 2; i++) {
            try (PgResultStream rs = statement.execute(List.of())) {
                assertEquals(2, drain(rs));
            }
        }
        assertFalse(connection.isBroken());
    }

    @Test
    void namedPreparedCommandStillCompletesWhilePriming() {
        CoreConnection connection = connect(preparedServer(
                BackendWire.noData(),
                BackendWire.bindComplete(),
                BackendWire.commandComplete("UPDATE 4"),
                BackendWire.readyForQuery('I')));
        PgPreparedStatement statement = connection.prepare("UPDATE t SET x = 1");

        try (PgResultStream rs = statement.execute(List.of())) {
            assertEquals(4L, rs.summary().affectedRows().getAsLong());
            assertFalse(rs.next());
        }
    }
}
