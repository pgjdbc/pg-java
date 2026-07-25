package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.framing.Frame;

/**
 * Pins that clearing the prepared-statement cache costs <em>one</em> round trip, not one per cached
 * statement (N5.7).
 *
 * <p>{@code invalidateCachesForSessionCommand} used to call {@code deallocate} in a loop, and
 * {@code deallocate} queues a name and immediately flushes a Close+Sync and drains it. The
 * connection is idle at that point, so nothing coalesced the flushes: a {@code SET search_path} on a
 * connection with N cached statements cost N sequential Close+Sync exchanges before the SET was even
 * sent, up to 256 at the default cache size.
 *
 * <p>The shape of the frontend frame stream is the whole assertion: the Closes must arrive as one
 * run terminated by a single Sync ({@code CC...CS}), not interleaved one-per-Sync
 * ({@code CSCSCS...}). Counting Closes alone would not catch the regression -- the same messages
 * reach the wire either way; only the batching differs.
 */
class CacheInvalidationDeallocationBatchTest {

    /** Number of statements promoted into the cache before the invalidating command. */
    private static final int CACHED_STATEMENTS = 4;

    /**
     * Answers the exchanges this test drives, and records every frontend frame type in order:
     * prepare (Parse+Describe+Sync), prepared execute (Bind+Execute+Sync), the simple-query SET,
     * and a Close run terminated by Sync.
     */
    private static final class Script implements MockServer.Reaction {

        /** Frontend message type bytes in the order the driver sent them. */
        final List<Character> frames = new ArrayList<>();

        private boolean sawParse;
        private boolean sawBind;
        private int closesThisSection;

        @Override
        public void react(MockServer server, Frame frame) {
            char type = (char) frame.type();
            frames.add(type);
            switch (type) {
                case 'P' -> sawParse = true;
                case 'B' -> sawBind = true;
                case 'C' -> closesThisSection++;
                case 'Q' -> server.send(BackendWire.commandComplete("SET"), BackendWire.readyForQuery('I'));
                case 'S' -> {
                    if (sawParse) {
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.parameterDescription(),
                                BackendWire.rowDescription1("n", Oids.INT4, ProtocolConstants.FORMAT_TEXT),
                                BackendWire.readyForQuery('I'));
                    } else if (closesThisSection > 0) {
                        for (int i = 0; i < closesThisSection; i++) {
                            server.send(BackendWire.closeComplete());
                        }
                        server.send(BackendWire.readyForQuery('I'));
                    } else if (sawBind) {
                        server.send(
                                BackendWire.bindComplete(),
                                BackendWire.dataRow("1"),
                                BackendWire.commandComplete("SELECT 1"),
                                BackendWire.readyForQuery('I'));
                    } else {
                        server.send(BackendWire.readyForQuery('I'));
                    }
                    sawParse = false;
                    sawBind = false;
                    closesThisSection = 0;
                }
                default -> {
                    /* Describe/Execute are answered on the terminating Sync */
                }
            }
        }
    }

    /** prepareThreshold 1 so every distinct statement promotes into the cache on its first execute. */
    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .prepareThreshold(1)
                .preparedStatementCacheQueries(CACHED_STATEMENTS)
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void clearingTheCacheSendsEveryCloseInOneSyncSection() {
        Script script = new Script();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        for (int i = 0; i < CACHED_STATEMENTS; i++) {
            try (PgResultStream rows = connection.execute("SELECT " + i + " AS n", List.of())) {
                while (rows.next()) {
                    // drain
                }
            }
        }
        int beforeInvalidation = script.frames.size();

        // Invalidates the statement cache: every promoted statement must be freed server-side.
        connection.execute("SET search_path TO app").close();

        List<Character> tail = script.frames.subList(beforeInvalidation, script.frames.size());
        assertEquals(
                CACHED_STATEMENTS,
                tail.stream().filter(c -> c == 'C').count(),
                () -> "expected one Close per cached statement, got " + tail);
        assertTrue(
                closeRunEndsAtOneSync(tail),
                () -> "expected the Closes to be batched into a single Sync section (CC..CS), got " + tail);
        connection.close();
    }

    /**
     * Whether every Close in {@code frames} falls inside one Sync-terminated section: walking the
     * frames, no Sync may separate two Closes. The per-statement-flush regression produces
     * {@code C S C S C S ...}, which this rejects.
     */
    private static boolean closeRunEndsAtOneSync(List<Character> frames) {
        boolean seenClose = false;
        boolean closedSection = false;
        for (char type : frames) {
            if (type == 'C') {
                if (closedSection) {
                    return false; // a Close after the Close section's Sync: they were not batched
                }
                seenClose = true;
            } else if (type == 'S' && seenClose) {
                closedSection = true;
            }
        }
        return seenClose;
    }
}
