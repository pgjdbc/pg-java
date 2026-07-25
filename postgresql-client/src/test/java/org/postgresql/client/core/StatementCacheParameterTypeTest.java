package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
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
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;

/**
 * Pins A7-F1/F2 (analysis-007): promotion to a named statement must declare the same parameter-type
 * OIDs the unnamed fast path declares, and the cache key must include those OIDs. The mock server
 * records each Parse's declared parameter OIDs, so the promoted Parse's type hints and the
 * re-prepare on a differing type profile are directly observable without a live server.
 */
class StatementCacheParameterTypeTest {

    /** A recorded Parse: the query text and its declared parameter-type OIDs. */
    private record ParsedStatement(String sql, int[] paramOids) {}

    /** Scripts the extended-protocol exchanges and records every Parse's SQL and declared OIDs. */
    private static final class ParseCapturingScript implements MockServer.Reaction {
        final List<ParsedStatement> parses = new ArrayList<>();
        private boolean sawParse;
        private boolean sawBind;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> {
                    PgReadBuffer reader = frame.payloadReader();
                    reader.readCString(); // statement name
                    String sql = reader.readCString();
                    int count = reader.readUnsignedShort();
                    int[] oids = new int[count];
                    for (int i = 0; i < count; i++) {
                        oids[i] = reader.readInt();
                    }
                    parses.add(new ParsedStatement(sql, oids));
                    sawParse = true;
                }
                case 'B' -> sawBind = true;
                case 'S' -> {
                    if (sawParse && !sawBind) {
                        // prepare(): Parse + Describe.statement + Sync
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.parameterDescription(),
                                BackendWire.rowDescription("c"),
                                BackendWire.readyForQuery('I'));
                    } else if (sawBind) {
                        // The unnamed path parses and describes the portal in the same batch (so it
                        // gets a ParseComplete and a RowDescription); the named prepared path skips the
                        // portal Describe (task 1), so no RowDescription arrives.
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

    private static void runSelect(CoreConnection connection, String sql, Object parameter) {
        try (PgResultStream rs = connection.execute(sql, List.of(parameter))) {
            assertTrue(rs.next());
        }
    }

    private static List<int[]> oidsFor(ParseCapturingScript script, String sql) {
        return script.parses.stream()
                .filter(p -> p.sql().equals(sql))
                .map(ParsedStatement::paramOids)
                .toList();
    }

    @Test
    void promotedParseDeclaresParameterOids() {
        ParseCapturingScript script = new ParseCapturingScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        // prepareThreshold=1, so the first execute promotes to a named statement immediately.
        runSelect(connection, "SELECT $1", 5_000_000_000L);

        List<int[]> parses = oidsFor(script, "SELECT $1");
        assertEquals(1, parses.size(), "the query is prepared once");
        assertArrayEquals(
                new int[] {Oids.INT8},
                parses.get(0),
                "the promoted Parse must declare the codec-derived OID (int8 for a Long), not drop it");
    }

    @Test
    void differentParameterTypesReprepareUnderDistinctKeys() {
        ParseCapturingScript script = new ParseCapturingScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        // Same SQL text, two different Java parameter types: each must prepare its own statement so a
        // Bind never runs against a statement parsed for the other type profile (ADR-0012 / A7-F2).
        runSelect(connection, "SELECT $1", 42L); // Long -> int8
        runSelect(connection, "SELECT $1", "x"); // String -> string OID

        List<int[]> parses = oidsFor(script, "SELECT $1");
        assertEquals(2, parses.size(), "a differing parameter type profile must re-prepare, not collide");
        assertArrayEquals(new int[] {Oids.INT8}, parses.get(0), "first profile declares int8");
        assertFalse(java.util.Arrays.equals(parses.get(0), parses.get(1)), "the two profiles declare different OIDs");
    }

    @Test
    void memoizesCacheKeyForRepeatedIdenticalInputs() {
        // N5.7 P9: a repeated execute of the same statement (same SQL + parameter-type OIDs +
        // search_path) must reuse the memoized key instead of rebuilding it, without changing the
        // key that a differing type profile produces.
        CoreConnection connection = connect(new MockServer());
        String sql = "SELECT $1";

        String first = connection.cacheKeyMemoized(sql, new int[] {Oids.INT8});
        String second = connection.cacheKeyMemoized(sql, new int[] {Oids.INT8});
        assertSame(first, second, "identical (sql, oids, search_path) must reuse the memoized key instance");

        String textProfile = connection.cacheKeyMemoized(sql, new int[] {Oids.TEXT});
        assertNotEquals(first, textProfile, "a different parameter-type profile must produce a different key");

        String backToInt = connection.cacheKeyMemoized(sql, new int[] {Oids.INT8});
        assertEquals(first, backToInt, "the same profile again produces an equal key");
        assertNotSame(first, backToInt, "...rebuilt after an intervening profile change, not the stale memo");
    }
}
