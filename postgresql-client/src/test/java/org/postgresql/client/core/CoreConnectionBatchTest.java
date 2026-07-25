package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
 * Pins the pipelined batch primitive {@link CoreConnection#executeBatch} (N5.2): the statement is
 * parsed once and Bind/Execute stream in windows terminated by a single Sync (so N items cost
 * ceil(N/window) round-trips), each window is an implicit transaction whose failure rolls back only
 * that window, and the returned/thrown update counts cover the fully-committed prior windows. The
 * mock server records Sync/Parse counts and injects an error at a chosen item, so all of this is
 * observable without a live server.
 */
class CoreConnectionBatchTest {

    /** Scripts pipelined-batch responses per Sync, optionally erroring one item's Execute. */
    private static final class BatchScript implements MockServer.Reaction {
        final int errorAtItem; // 0-based item index (across the whole batch) whose Execute errors; -1 = none
        final String errorSqlState;
        int syncs;
        int parses;
        int closes; // total frontend Close frames seen (piggybacked or deferred deallocations)
        private int bindsThisWindow;
        private boolean sawParseThisWindow;
        private boolean sawCloseThisWindow;
        private int globalItem;

        BatchScript(int errorAtItem) {
            this(errorAtItem, "23505");
        }

        BatchScript(int errorAtItem, String errorSqlState) {
            this.errorAtItem = errorAtItem;
            this.errorSqlState = errorSqlState;
        }

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> {
                    parses++;
                    sawParseThisWindow = true;
                }
                case 'B' -> bindsThisWindow++;
                case 'C' -> {
                    sawCloseThisWindow = true; // frontend Close (the piggybacked deallocate)
                    closes++;
                }
                case 'S' -> {
                    syncs++;
                    if (sawParseThisWindow) {
                        server.send(BackendWire.parseComplete());
                    }
                    boolean errored = false;
                    for (int i = 0; i < bindsThisWindow; i++) {
                        server.send(BackendWire.bindComplete());
                        if (globalItem == errorAtItem) {
                            server.send(BackendWire.errorResponse("ERROR", errorSqlState, "scripted batch failure"));
                            errored = true;
                            globalItem++;
                            break; // the real server skips the remaining items to the Sync
                        }
                        server.send(BackendWire.commandComplete("INSERT 0 1"));
                        globalItem++;
                    }
                    if (!errored && sawCloseThisWindow) {
                        server.send(BackendWire.closeComplete());
                    }
                    server.send(BackendWire.readyForQuery('I'));
                    bindsThisWindow = 0;
                    sawParseThisWindow = false;
                    sawCloseThisWindow = false;
                }
                default -> {
                    /* Execute ('E') is answered on the terminating Sync */
                }
            }
        }
    }

    private static CoreConnection connect(MockServer server) {
        return connect(
                server,
                PgConnectionConfig.builder()
                        .host("h")
                        .user("app")
                        .database("appdb")
                        .build());
    }

    private static CoreConnection connect(MockServer server, PgConnectionConfig config) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static List<Object[]> sets(int n) {
        List<Object[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new Object[] {i + 1});
        }
        return out;
    }

    @Test
    void pipelinesAllItemsInOneWindow() {
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(3), 10);

        assertArrayEquals(new long[] {1, 1, 1}, counts);
        assertEquals(1, script.parses, "the statement is parsed once");
        assertEquals(1, script.syncs, "one window means one round trip");
    }

    @Test
    void chunksIntoWindowsWithOneSyncEach() {
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(3), 2);

        assertArrayEquals(new long[] {1, 1, 1}, counts);
        assertEquals(1, script.parses, "parsed once, reused across windows");
        assertEquals(2, script.syncs, "3 items in windows of 2 = 2 round trips");
    }

    @Test
    void byteBudgetSplitsWindowsEvenWithAHugeWindowCount() {
        // Task 10: the write-through windowing closes a window when the outbound buffer reaches the
        // byte budget (8 MB), not only on the item count. Three ~5 MB values push the buffer past the
        // budget after the second item, so the batch splits into more than one window despite window=1000.
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        String big = "x".repeat(5 * 1024 * 1024);
        List<Object[]> sets = List.of(new Object[] {big}, new Object[] {big}, new Object[] {big});
        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets, 1000);

        assertArrayEquals(new long[] {1, 1, 1}, counts);
        assertEquals(1, script.parses, "parsed once, reused across windows");
        assertTrue(script.syncs >= 2, "the byte budget must split the batch despite the large window count");
    }

    @Test
    void windowErrorReportsPriorWindowCounts() {
        // window=1 makes each item its own atomic window; item index 1 fails, so item 0's window
        // committed and is reported, matching the per-row failure prefix.
        BatchScript script = new BatchScript(1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        PgBatchException e = assertThrows(
                PgBatchException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(3), 1));
        assertEquals("23505", e.sqlState());
        assertArrayEquals(new long[] {1}, e.updateCounts());
    }

    @Test
    void failedWindowRollsBackItsPartialCounts() {
        // window covers all 3 items; item 1 fails, so the whole window rolls back and no counts are
        // reported (chunk-atomic), even though item 0 completed before the error.
        BatchScript script = new BatchScript(1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        PgBatchException e = assertThrows(
                PgBatchException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(3), 10));
        assertEquals("23505", e.sqlState());
        assertArrayEquals(new long[] {}, e.updateCounts());
    }

    @Test
    void failedWindowDefersItsRunStatementCloseToTheNextIdleBoundary() {
        // analysis-011 F3 / N5.9: a window that fails before its run's Close is piggybacked must still
        // free the run's named statement -- but without the old extra Close+Sync round trip on the error
        // path. The name joins the deferred-deallocation queue and flushes when the connection next
        // returns to idle. window=1 and an error on item 0 means no piggyback ran.
        BatchScript script = new BatchScript(0);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        assertThrows(
                PgBatchException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(3), 1));
        assertEquals(0, script.closes, "no immediate close round trip on the error path");
        assertEquals(1, script.syncs, "only the failing window's Sync ran (no close exchange)");

        // The next call's idle boundary flushes the deferred Close (one), then the new run piggybacks
        // its own (two).
        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(1), 10);
        assertArrayEquals(new long[] {1}, counts);
        assertEquals(2, script.closes, "deferred deallocation plus the new run's piggybacked close");
    }

    @Test
    void repeatedBatchPromotesToACachedStatementAndSkipsParseAndClose() {
        // N5.9: batch runs share the prepared-statement cache. With prepareThreshold=2, the second
        // call promotes the (SQL, profile) into a cached server statement via a synchronous prepare;
        // from then on the batch binds it directly -- no Parse and no Close on the wire at all.
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(
                new MockServer().onMessage(script),
                PgConnectionConfig.builder()
                        .host("h")
                        .user("app")
                        .database("appdb")
                        .prepareThreshold(2)
                        .build());

        assertArrayEquals(new long[] {1, 1}, connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(2), 10));
        assertEquals(1, script.parses, "call 1 is below the threshold: a fresh per-call statement");
        assertEquals(1, script.closes, "call 1 piggybacks its Close");

        assertArrayEquals(new long[] {1, 1}, connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(2), 10));
        assertEquals(2, script.parses, "call 2 promotes: one synchronous prepare Parse, none in the batch");
        assertEquals(1, script.closes, "the cached statement is never closed by the batch");

        assertArrayEquals(new long[] {1, 1}, connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(2), 10));
        assertEquals(2, script.parses, "call 3 hits the cache: no Parse at all");
        assertEquals(1, script.closes);
    }

    @Test
    void cachedBatchStatementIsInvalidatedWhenThePlanChanges() {
        // N5.9: a 0A000 failure on a cached batch statement (cached plan must not change) drops the
        // cache entry and queues its deallocation, so the next call re-prepares instead of failing
        // forever. prepareThreshold=1 promotes on the first call.
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .prepareThreshold(1)
                .build();
        BatchScript script = new BatchScript(2, "0A000");
        CoreConnection connection = connect(new MockServer().onMessage(script), config);

        assertArrayEquals(new long[] {1, 1}, connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(2), 10));
        assertEquals(1, script.parses, "promoted on first use (threshold 1): the prepare's Parse");

        PgBatchException e = assertThrows(
                PgBatchException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(1), 10));
        assertEquals("0A000", e.sqlState());

        // The entry was invalidated: the next call re-promotes with a fresh prepare, and the old
        // statement's deferred Close flushes at that call's idle boundary.
        assertArrayEquals(new long[] {1}, connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(1), 10));
        assertEquals(2, script.parses, "the invalidated statement was re-prepared");
        assertEquals(1, script.closes, "the invalidated statement's deferred deallocation was flushed");
    }

    @Test
    void rowReturningBatchElementFails() {
        // A9-F1: a batch element that returns a result set (SELECT ?, INSERT ... RETURNING) must fail
        // the batch, not silently discard its rows. The mock returns a DataRow per Execute.
        CoreConnection connection = connect(new MockServer().onMessage(new RowReturningScript()));

        PgBatchException e =
                assertThrows(PgBatchException.class, () -> connection.executeBatch("SELECT $1", sets(2), 10));
        assertEquals("0100E", e.sqlState(), "pgjdbc's TOO_MANY_RESULTS state");
        assertEquals(0, e.updateCounts().length, "the failing window's items are not counted");
    }

    @Test
    void unresolvableFirstSetFailsFastBeforeAnySend() {
        // analysis-011 F1: sets are resolved lazily one at a time, but set 0 is resolved before the
        // connection is marked busy, so a bad first set (here a List with no registered array codec)
        // still fails clean -- the original error, nothing sent, no committed prefix.
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        List<Object[]> sets = List.<Object[]>of(new Object[] {List.of(new Object())});
        PgException e = assertThrows(
                PgException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets, 10));
        assertFalse(e instanceof PgBatchException, "nothing committed, so it is not a batch (prefix) failure");
        assertEquals(0, script.syncs, "a first-set resolution error must surface before any window is sent");
    }

    @Test
    void unresolvableLaterSetReportsCommittedPrefix() {
        // analysis-011 F1: a resolution error on a later, differently-typed set surfaces mid-batch (after
        // earlier windows committed) rather than before any send. window=1 commits set 0 in its own
        // window; set 1's window is still being built when set 2 fails to resolve, so only set 0 counts.
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));

        List<Object[]> mixed = new ArrayList<>();
        mixed.add(new Object[] {10}); // int4, committed in window 0
        mixed.add(new Object[] {20}); // int4, window 1 built but not flushed when the next set fails
        mixed.add(new Object[] {List.of(new Object())}); // no registered array codec -> resolution error
        PgBatchException e = assertThrows(
                PgBatchException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", mixed, 1));
        assertArrayEquals(new long[] {1}, e.updateCounts(), "only the fully-committed prefix is counted");

        // The connection was released cleanly, so it is usable for the next batch.
        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(1), 10);
        assertArrayEquals(new long[] {1}, counts);
    }

    @Test
    void writeThroughEncodeFailureReleasesTheConnection() {
        // A codec that fails only at write-through encode time (not at resolution) throws while the
        // Bind is appended, before the window is flushed. That must release the connection, not leave
        // it busy forever (A12-M11): a following batch on the same connection must succeed.
        BatchScript script = new BatchScript(-1);
        CoreConnection connection = connect(new MockServer().onMessage(script));
        connection.registerCodec(new EncodeBombCodec());

        List<Object[]> bomb = List.<Object[]>of(new Object[] {new EncodeBomb()});
        PgException e = assertThrows(
                PgException.class, () -> connection.executeBatch("INSERT INTO t (v) VALUES ($1)", bomb, 10));
        assertTrue(e.getMessage().contains("boom at encode"), "the codec's encode error must surface");
        assertEquals(0, script.syncs, "nothing was flushed, so no window ran");

        // The connection is idle again, not stuck busy.
        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", sets(1), 10);
        assertArrayEquals(new long[] {1}, counts);
    }

    /** A value whose codec is found by class (resolution succeeds) but which fails at encode time. */
    private static final class EncodeBomb {}

    private static final class EncodeBombCodec implements org.postgresql.client.core.codec.Codec<EncodeBomb> {
        @Override
        public Class<EncodeBomb> javaType() {
            return EncodeBomb.class;
        }

        @Override
        public int[] oids() {
            return new int[] {Oids.TEXT};
        }

        @Override
        public EncodeBomb decode(
                org.postgresql.client.protocol.buffer.ByteSlice value,
                int formatCode,
                org.postgresql.client.core.codec.CodecContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] encodeText(EncodeBomb value, org.postgresql.client.core.codec.CodecContext context) {
            throw new PgException("boom at encode");
        }
    }

    @Test
    void heterogeneousBatchParsesPerTypeProfile() {
        // A9-F2: sets that declare different parameter-type OIDs must not bind through one statement
        // parsed for the first set's types. Here row 0 binds Integer (int4), row 1 binds Long (int8).
        OidCapturingBatchScript script = new OidCapturingBatchScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        List<Object[]> mixed = new ArrayList<>();
        mixed.add(new Object[] {1}); // Integer -> int4
        mixed.add(new Object[] {2L}); // Long -> int8
        long[] counts = connection.executeBatch("INSERT INTO t (v) VALUES ($1)", mixed, 10);

        assertArrayEquals(new long[] {1, 1}, counts);
        assertEquals(2, script.parseOids.size(), "each type profile is parsed separately");
        assertArrayEquals(new int[] {Oids.INT4}, script.parseOids.get(0), "first run declares int4");
        assertArrayEquals(new int[] {Oids.INT8}, script.parseOids.get(1), "second run declares int8");
    }

    /** Records each Parse's declared parameter-type OIDs across a pipelined batch. */
    private static final class OidCapturingBatchScript implements MockServer.Reaction {
        final List<int[]> parseOids = new ArrayList<>();
        private int binds;
        private boolean sawParse;
        private boolean sawClose;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> {
                    PgReadBuffer reader = frame.payloadReader();
                    reader.readCString(); // statement name
                    reader.readCString(); // sql
                    int count = reader.readUnsignedShort();
                    int[] oids = new int[count];
                    for (int i = 0; i < count; i++) {
                        oids[i] = reader.readInt();
                    }
                    parseOids.add(oids);
                    sawParse = true;
                }
                case 'B' -> binds++;
                case 'C' -> sawClose = true;
                case 'S' -> {
                    if (sawParse) {
                        server.send(BackendWire.parseComplete());
                    }
                    for (int i = 0; i < binds; i++) {
                        server.send(BackendWire.bindComplete());
                        server.send(BackendWire.commandComplete("INSERT 0 1"));
                    }
                    if (sawClose) {
                        server.send(BackendWire.closeComplete());
                    }
                    server.send(BackendWire.readyForQuery('I'));
                    binds = 0;
                    sawParse = false;
                    sawClose = false;
                }
                default -> {
                    /* Execute is answered on the terminating Sync */
                }
            }
        }
    }

    /** Scripts a pipelined batch whose every Execute returns one row (a row-returning statement). */
    private static final class RowReturningScript implements MockServer.Reaction {
        private int binds;
        private boolean sawParse;
        private boolean sawClose;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> sawParse = true;
                case 'B' -> binds++;
                case 'C' -> sawClose = true;
                case 'S' -> {
                    if (sawParse) {
                        server.send(BackendWire.parseComplete());
                    }
                    for (int i = 0; i < binds; i++) {
                        server.send(BackendWire.bindComplete());
                        server.send(BackendWire.dataRow("1"));
                        server.send(BackendWire.commandComplete("SELECT 1"));
                    }
                    if (sawClose) {
                        server.send(BackendWire.closeComplete());
                    }
                    server.send(BackendWire.readyForQuery('I'));
                    binds = 0;
                    sawParse = false;
                    sawClose = false;
                }
                default -> {
                    /* Execute is answered on the terminating Sync */
                }
            }
        }
    }
}
