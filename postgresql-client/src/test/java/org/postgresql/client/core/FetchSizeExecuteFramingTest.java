package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.framing.Frame;

/**
 * Pins the fetchSize framing contract behind misc-improvements #11: fetchSize 0 (the default,
 * unbounded) runs the whole result from a single {@code Execute} with no extra round trips, while a
 * positive fetchSize bounds memory by batching -- one {@code Execute} + {@code Flush} per batch,
 * resumed on {@code PortalSuspended}. The reaction counts the outbound {@code Execute} frames.
 */
class FetchSizeExecuteFramingTest {

    private static final String SELECT = "SELECT id FROM t";

    /** Unbounded path: replies to the single Sync with the whole result; counts Execute frames. */
    private static final class UnboundedScript implements MockServer.Reaction {
        int executeCount;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'E' -> executeCount++;
                case 'S' ->
                    server.send(
                            BackendWire.parseComplete(),
                            BackendWire.bindComplete(),
                            BackendWire.rowDescription1("id", Oids.INT4, ProtocolConstants.FORMAT_TEXT),
                            BackendWire.dataRow("1"),
                            BackendWire.dataRow("2"),
                            BackendWire.commandComplete("SELECT 2"),
                            BackendWire.readyForQuery('I'));
                default -> {
                    /* Parse/Bind/Describe/Execute answered together on Sync */
                }
            }
        }
    }

    /** Bounded path: each Flush yields a batch of two rows then PortalSuspended, until exhausted. */
    private static final class BoundedScript implements MockServer.Reaction {
        int executeCount;
        private int flushCount;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'E' -> executeCount++;
                case 'H' -> {
                    flushCount++;
                    if (flushCount == 1) {
                        // First flush also carries ParseComplete/BindComplete and the RowDescription.
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.bindComplete(),
                                BackendWire.rowDescription1("id", Oids.INT4, ProtocolConstants.FORMAT_TEXT));
                    }
                    if (flushCount < 3) {
                        server.send(BackendWire.dataRow("1"), BackendWire.dataRow("2"), BackendWire.portalSuspended());
                    } else {
                        // Final batch: the portal is exhausted, so CommandComplete, not a suspend.
                        server.send(BackendWire.dataRow("5"), BackendWire.commandComplete("SELECT 5"));
                    }
                }
                case 'S' -> server.send(BackendWire.readyForQuery('I'));
                default -> {
                    /* Parse/Bind/Describe answered on the first Flush */
                }
            }
        }
    }

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .preparedStatementCacheQueries(0) // force the unnamed path (no prepare exchange)
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static int drain(CoreConnection connection, int fetchSize) {
        int rows = 0;
        try (PgResultStream rs = connection.execute(SELECT, List.of(), fetchSize)) {
            while (rs.next()) {
                rows++;
            }
        }
        return rows;
    }

    @Test
    void unboundedFetchSendsSingleExecute() {
        UnboundedScript script = new UnboundedScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        assertEquals(2, drain(connection, 0));
        assertEquals(1, script.executeCount, "fetchSize 0 must run the whole result in one Execute");
    }

    @Test
    void boundedFetchSizeResumesPortalPerBatch() {
        BoundedScript script = new BoundedScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        assertEquals(5, drain(connection, 2));
        assertEquals(3, script.executeCount, "fetchSize 2 over 5 rows must Execute once per batch (3 batches)");
    }
}
