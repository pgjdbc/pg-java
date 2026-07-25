package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import org.postgresql.client.protocol.framing.Frame;

/**
 * Pins the heterogeneous multi-statement batch primitive {@link CoreConnection#executeMultiStatementBatch}
 * (N5.9, ADR-0021): the multi-row {@code VALUES} chunks stream as distinct statements under a <em>single</em>
 * Sync (one implicit transaction, one round trip -- not a Sync per chunk), and any chunk's error rolls the
 * whole section back and throws (all-or-nothing). The mock server records Parse/Bind/Close/Sync counts and
 * can inject an error at a chosen chunk, so the wire behavior is observable without a live server.
 * Cross-call statement-cache reuse is covered end-to-end against a real server in
 * {@code BatchMultiValuesRewriteIT}.
 */
class CoreConnectionMultiStatementBatchTest {

    /** Scripts a single Sync section for a set of distinct statements, optionally erroring one chunk. */
    private static final class MultiStatementScript implements MockServer.Reaction {
        final int errorAtChunk; // 0-based chunk whose Execute errors; -1 = none
        int syncs;
        int parses;
        int binds;
        int closes;

        MultiStatementScript(int errorAtChunk) {
            this.errorAtChunk = errorAtChunk;
        }

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> parses++;
                case 'B' -> binds++;
                case 'C' -> closes++;
                case 'S' -> {
                    syncs++;
                    // The sink counts CommandCompletes in order and ignores Parse/Bind/Close completes, so
                    // emitting the section's acks grouped (rather than perfectly interleaved) is equivalent.
                    for (int i = 0; i < parses; i++) {
                        server.send(BackendWire.parseComplete());
                    }
                    boolean errored = false;
                    for (int i = 0; i < binds; i++) {
                        server.send(BackendWire.bindComplete());
                        if (i == errorAtChunk) {
                            server.send(BackendWire.errorResponse("ERROR", "23505", "scripted batch failure"));
                            errored = true;
                            break; // the real server skips the remaining messages to the Sync
                        }
                        server.send(BackendWire.commandComplete("INSERT 0 1"));
                    }
                    if (!errored) {
                        for (int i = 0; i < closes; i++) {
                            server.send(BackendWire.closeComplete());
                        }
                    }
                    server.send(BackendWire.readyForQuery('I'));
                }
                default -> {
                    /* Execute ('E') is answered on the terminating Sync */
                }
            }
        }
    }

    private static CoreConnection connect(MockServer server) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    /** Three distinct power-of-two chunk SQLs (a 100-row batch would decompose this way). */
    private static List<String> chunkSqls() {
        return List.of(
                "INSERT INTO t (v) VALUES ($1)",
                "INSERT INTO t (v) VALUES ($1),($2)",
                "INSERT INTO t (v) VALUES ($1),($2),($3)");
    }

    private static List<List<?>> chunkParams() {
        List<List<?>> params = new ArrayList<>();
        params.add(List.of(1));
        params.add(List.of(2, 3));
        params.add(List.of(4, 5, 6));
        return params;
    }

    @Test
    void runsAllChunksUnderOneSync() {
        MultiStatementScript script = new MultiStatementScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        long[] counts = connection.executeMultiStatementBatch(chunkSqls(), chunkParams());

        assertArrayEquals(new long[] {1, 1, 1}, counts);
        assertEquals(1, script.syncs, "all chunks share one Sync (one round trip), not a Sync per chunk");
        assertEquals(3, script.parses, "each distinct chunk statement is parsed once (per-call, below threshold)");
        assertEquals(3, script.closes, "each per-call chunk statement is freed with a piggybacked Close");
    }

    @Test
    void anyChunkFailureRollsBackTheWholeBatch() {
        MultiStatementScript script = new MultiStatementScript(1); // the second chunk errors
        CoreConnection connection = connect(new MockServer().onMessage(script));

        PgException e = assertThrows(
                PgException.class, () -> connection.executeMultiStatementBatch(chunkSqls(), chunkParams()));
        assertEquals("23505", e.sqlState());
        assertEquals(1, script.syncs, "still one Sync section for the whole batch");
    }

    @Test
    void anEmptyBatchRunsNothing() {
        MultiStatementScript script = new MultiStatementScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        long[] counts = connection.executeMultiStatementBatch(List.of(), List.of());

        assertArrayEquals(new long[] {}, counts);
        assertEquals(0, script.syncs, "an empty batch touches the wire not at all");
    }
}
