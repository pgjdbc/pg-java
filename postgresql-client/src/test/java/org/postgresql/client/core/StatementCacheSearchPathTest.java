package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;

/**
 * Verifies the search_path sensitivity of the prepared-statement cache (ADR-0012, analysis-004
 * F6): {@code setSearchPath} re-keys the cache, top-level SET/RESET of search_path and DISCARD
 * invalidate it (with server-side deallocation), and unrelated SETs leave it alone. The mock
 * server records every Parse's SQL text, so a cache hit vs re-prepare is directly observable.
 */
class StatementCacheSearchPathTest {

    private static final String SELECT = "SELECT * FROM t";

    /** Scripts the extended-protocol exchanges and records every Parse's SQL and every Close. */
    private static final class ExtendedProtocolScript implements MockServer.Reaction {
        final List<String> parsedSql = new ArrayList<>();
        int closes;
        private boolean sawParse;
        private boolean sawBind;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> {
                    PgReadBuffer reader = frame.payloadReader();
                    reader.readCString(); // statement name
                    parsedSql.add(reader.readCString());
                    sawParse = true;
                }
                case 'B' -> sawBind = true;
                case 'C' -> closes++;
                case 'Q' -> server.send(BackendWire.commandComplete("SET"), BackendWire.readyForQuery('I'));
                case 'S' -> {
                    if (sawParse && !sawBind) {
                        // prepare(): Parse + Describe.statement + Sync
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.parameterDescription(),
                                BackendWire.rowDescription("c"),
                                BackendWire.readyForQuery('I'));
                    } else if (sawBind) {
                        // bind/execute. The unnamed path parses and describes the portal in the same
                        // batch, so it gets a ParseComplete and a RowDescription; the named prepared
                        // path skips the portal Describe (task 1), so no RowDescription arrives.
                        if (sawParse) {
                            server.send(
                                    BackendWire.parseComplete(),
                                    BackendWire.bindComplete(),
                                    BackendWire.rowDescription("c"));
                        } else {
                            server.send(BackendWire.bindComplete());
                        }
                        server.send(
                                BackendWire.dataRow("1"),
                                BackendWire.commandComplete("SELECT 1"),
                                BackendWire.readyForQuery('I'));
                    } else {
                        // Close-only exchange (deallocate)
                        server.send(BackendWire.readyForQuery('I'));
                    }
                    sawParse = false;
                    sawBind = false;
                }
                default -> {
                    /* Describe/Execute need no per-frame response; answered on Sync */
                }
            }
        }
    }

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .prepareThreshold(1)
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static long parsesOf(ExtendedProtocolScript script, String sql) {
        return script.parsedSql.stream().filter(sql::equals).count();
    }

    private static void runSelect(CoreConnection connection) {
        try (PgResultStream rs = connection.execute(SELECT, List.of())) {
            assertTrue(rs.next());
            assertEquals("1", rs.currentRow().getString(1));
        }
    }

    @Test
    void setSearchPathReKeysCache() {
        ExtendedProtocolScript script = new ExtendedProtocolScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        runSelect(connection);
        runSelect(connection);
        assertEquals(1, parsesOf(script, SELECT), "second execution must be a cache hit");

        connection.setSearchPath("other");
        runSelect(connection);
        assertEquals(2, parsesOf(script, SELECT), "changed search_path must re-prepare under a new key");
    }

    @Test
    void topLevelSetSearchPathInvalidatesCache() {
        ExtendedProtocolScript script = new ExtendedProtocolScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        runSelect(connection);
        assertEquals(1, parsesOf(script, SELECT));

        connection.execute("SET search_path TO b").close();
        assertTrue(script.closes >= 1, "cached statement must be deallocated on invalidation");
        runSelect(connection);
        assertEquals(2, parsesOf(script, SELECT), "raw SET search_path must invalidate the cache");
    }

    @Test
    void discardInvalidatesCache() {
        ExtendedProtocolScript script = new ExtendedProtocolScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        runSelect(connection);
        assertEquals(1, parsesOf(script, SELECT));

        connection.execute("DISCARD ALL").close();
        runSelect(connection);
        assertEquals(2, parsesOf(script, SELECT), "DISCARD must invalidate the cache");
    }

    @Test
    void resetClearsClientTrackedSearchPath() {
        ExtendedProtocolScript script = new ExtendedProtocolScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        connection.setSearchPath("tenant_a");
        assertEquals("tenant_a", connection.parameters().get("search_path"));

        // DISCARD ALL resets search_path server-side; since PostgreSQL does not report it via
        // ParameterStatus, reset() must drop the stale client-tracked copy (analysis-011 F4).
        connection.reset();
        assertNull(connection.parameters().get("search_path"), "reset must drop the stale client-tracked search_path");
    }

    @Test
    void unrelatedSetDoesNotInvalidate() {
        ExtendedProtocolScript script = new ExtendedProtocolScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        runSelect(connection);
        connection.execute("SET statement_timeout = 0").close();
        runSelect(connection);
        assertEquals(1, parsesOf(script, SELECT), "an unrelated SET must not invalidate the cache");
        assertEquals(0, script.closes, "no deallocation for an unrelated SET");
    }
}
