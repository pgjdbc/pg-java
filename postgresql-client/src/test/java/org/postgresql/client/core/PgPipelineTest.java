package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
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
 * Pins the general pipelining API (ADR-0019, C11.4/N6.4) against the scripted in-memory server:
 * message sequences (one Sync per section, a protocol Flush when reading before a Sync, the
 * byte-budget auto-flush), strict-FIFO result consumption, section error/skip/recovery semantics,
 * and that the connection is released reusable in every path.
 */
class PgPipelineTest {

    /**
     * Scripts per-statement outcomes in queue order and emits them when the frontend requests
     * output ({@code Flush}/{@code Sync}), mirroring the real server's skip-until-Sync behavior
     * after an error. Also records the frontend frame-type sequence for exact pinning.
     */
    private static final class PipelineScript implements MockServer.Reaction {
        record Outcome(String[] rows, String tag, String errorSqlState) {
            static Outcome rows(String tag, String... rows) {
                return new Outcome(rows, tag, null);
            }

            static Outcome command(String tag) {
                return new Outcome(null, tag, null);
            }

            static Outcome error(String sqlState) {
                return new Outcome(null, null, sqlState);
            }
        }

        final StringBuilder frames = new StringBuilder();
        int syncs;
        int flushRequests;
        int parses;
        private final ArrayDeque<Outcome> outcomes = new ArrayDeque<>();
        private final ArrayDeque<Outcome> pendingEmit = new ArrayDeque<>();
        private boolean aborted;

        PipelineScript expect(Outcome... scripted) {
            outcomes.addAll(List.of(scripted));
            return this;
        }

        @Override
        public void react(MockServer server, Frame frame) {
            char type = (char) frame.type();
            frames.append(type);
            switch (type) {
                case 'P' -> parses++;
                case 'E' -> pendingEmit.add(outcomes.poll());
                case 'H' -> {
                    flushRequests++;
                    emit(server);
                }
                case 'S' -> {
                    syncs++;
                    emit(server);
                    aborted = false;
                    server.send(BackendWire.readyForQuery('I'));
                }
                default -> {
                    /* Bind/Describe are acknowledged when their statement emits */
                }
            }
        }

        private void emit(MockServer server) {
            while (!pendingEmit.isEmpty()) {
                Outcome outcome = pendingEmit.poll();
                if (aborted) {
                    continue; // the real server discards messages after an error until the Sync
                }
                server.send(BackendWire.parseComplete(), BackendWire.bindComplete());
                if (outcome.errorSqlState() != null) {
                    server.send(BackendWire.errorResponse("ERROR", outcome.errorSqlState(), "scripted failure"));
                    aborted = true;
                    continue;
                }
                if (outcome.rows() != null) {
                    server.send(BackendWire.rowDescription("v"));
                    for (String value : outcome.rows()) {
                        server.send(BackendWire.dataRow(value));
                    }
                } else {
                    server.send(BackendWire.noData());
                }
                server.send(BackendWire.commandComplete(outcome.tag()));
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

    /** Runs one plain execute to prove the connection was released reusable (script must expect it). */
    private static void assertReusable(CoreConnection connection, PipelineScript script) {
        script.expect(PipelineScript.Outcome.rows("SELECT 1", "1"));
        try (PgResultStream rs = connection.execute("SELECT 1", List.of())) {
            assertTrue(rs.next());
            assertEquals("1", rs.currentRow().getString(1));
            assertFalse(rs.next());
        }
    }

    @Test
    void queuesThreeStatementsIntoOneSyncAndReadsInOrder() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.rows("SELECT 2", "a", "b"),
                        PipelineScript.Outcome.command("UPDATE 3"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement insert = pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(1));
            PgPipelineStatement select = pipeline.queue("SELECT v FROM t");
            PgPipelineStatement update = pipeline.queue("UPDATE t SET v = v");
            pipeline.sync();

            try (PgResultStream rs = insert.results()) {
                assertFalse(rs.next());
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
            try (PgResultStream rs = select.results()) {
                assertTrue(rs.next());
                assertEquals("a", rs.currentRow().getString(1));
                assertTrue(rs.next());
                assertEquals("b", rs.currentRow().getString(1));
                assertFalse(rs.next());
            }
            try (PgResultStream rs = update.results()) {
                assertFalse(rs.next());
                assertEquals(3, rs.summary().affectedRowsOrElse(-1));
            }
        }
        assertEquals(1, script.syncs, "three statements share one Sync section");
        assertEquals(3, script.parses);
        assertTrue(
                script.frames.toString().startsWith("PBDEPBDEPBDES"),
                "the whole section pipelines before the Sync: " + script.frames);
        assertReusable(connection, script);
    }

    @Test
    void sectionErrorSkipsSameSectionStatementsAndLaterSectionsRecover() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.error("23505"),
                        // The third statement reaches the server but is discarded (aborted
                        // section): its scripted outcome is consumed by the script's Execute
                        // bookkeeping and never emitted.
                        PipelineScript.Outcome.command("DISCARDED"),
                        PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement ok = pipeline.queue("INSERT INTO t (id) VALUES (1)");
            PgPipelineStatement dup = pipeline.queue("INSERT INTO t (id) VALUES (1)");
            PgPipelineStatement skipped = pipeline.queue("INSERT INTO t (id) VALUES (2)");
            pipeline.sync();
            PgPipelineStatement nextSection = pipeline.queue("INSERT INTO t (id) VALUES (3)");
            pipeline.sync();

            try (PgResultStream rs = ok.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
            PgException failure = assertThrows(PgException.class, dup::results);
            assertEquals("23505", failure.sqlState());

            PgException skip = assertThrows(PgException.class, skipped::results);
            assertTrue(skip.getMessage().contains("skipped"), skip.getMessage());
            assertNotNull(skip.getCause(), "the skip cause is the section's first error");
            assertEquals("23505", ((PgException) skip.getCause()).sqlState());

            try (PgResultStream rs = nextSection.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
        }
        assertEquals(2, script.syncs, "two sections, two Syncs; no recovery Sync was needed");
        assertReusable(connection, script);
    }

    @Test
    void errorWithNoQueuedSyncInjectsARecoverySync() {
        PipelineScript script = new PipelineScript().expect(PipelineScript.Outcome.error("42703"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement bad = pipeline.queue("SELECT nope FROM t");
            PgException failure = assertThrows(PgException.class, bad::results);
            assertEquals("42703", failure.sqlState());

            // The failed section was closed by the injected Sync; new statements run normally.
            script.expect(PipelineScript.Outcome.command("INSERT 0 1"));
            PgPipelineStatement after = pipeline.queue("INSERT INTO t (id) VALUES (1)");
            pipeline.sync();
            try (PgResultStream rs = after.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
        }
        assertEquals(2, script.syncs, "one injected recovery Sync plus the explicit one");
        assertReusable(connection, script);
    }

    @Test
    void readingBeforeAnySyncSendsAProtocolFlush() {
        PipelineScript script = new PipelineScript().expect(PipelineScript.Outcome.rows("SELECT 1", "x"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement select = pipeline.queue("SELECT v FROM t");
            try (PgResultStream rs = select.results()) {
                assertTrue(rs.next());
                assertEquals("x", rs.currentRow().getString(1));
                assertFalse(rs.next());
            }
            assertEquals(1, script.flushRequests, "reading before a Sync must request a flush ('H')");
            assertEquals(0, script.syncs, "no Sync was queued yet");
        }
        assertEquals(1, script.syncs, "close realigns the protocol with a final Sync");
        assertReusable(connection, script);
    }

    @Test
    void byteBudgetAutoFlushBuffersReadAheadRowsIntact() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.rows("SELECT 2", "first", "second"),
                        PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            // One parameter larger than the 64 KiB window budget: queueing it flushes the window
            // and drains its responses into the handle's buffer before anything is read.
            String big = "x".repeat(80 * 1024);
            PgPipelineStatement select = pipeline.queue("SELECT v FROM t WHERE pad <> $1", List.of(big));
            assertEquals(1, script.flushRequests, "the byte budget forces an auto-flush");

            PgPipelineStatement insert = pipeline.queue("INSERT INTO t (v) VALUES (1)");
            pipeline.sync();

            // The buffered (detached) rows must survive the later traffic unchanged.
            try (PgResultStream rs = select.results()) {
                assertTrue(rs.next());
                assertEquals("first", rs.currentRow().getString(1));
                assertTrue(rs.next());
                assertEquals("second", rs.currentRow().getString(1));
                assertFalse(rs.next());
            }
            try (PgResultStream rs = insert.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
        }
        assertReusable(connection, script);
    }

    @Test
    void handlesAreOneShotAndFifoDiscardsEarlierUnreadResults() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.rows("SELECT 1", "dropped"),
                        PipelineScript.Outcome.rows("SELECT 1", "kept"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement first = pipeline.queue("SELECT v FROM a");
            PgPipelineStatement second = pipeline.queue("SELECT v FROM b");
            pipeline.sync();

            // Reading the second statement first auto-completes (and discards) the first.
            try (PgResultStream rs = second.results()) {
                assertTrue(rs.next());
                assertEquals("kept", rs.currentRow().getString(1));
            }
            PgException consumed = assertThrows(PgException.class, first::results);
            assertTrue(consumed.getMessage().contains("consumed"), consumed.getMessage());

            PgException again = assertThrows(PgException.class, second::results);
            assertTrue(again.getMessage().contains("consumed"), again.getMessage());
        }
        assertReusable(connection, script);
    }

    @Test
    void queueingWhileAResultStreamIsOpenThrows() {
        PipelineScript script = new PipelineScript().expect(PipelineScript.Outcome.rows("SELECT 2", "a", "b"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement select = pipeline.queue("SELECT v FROM t");
            pipeline.sync();
            try (PgResultStream rs = select.results()) {
                assertTrue(rs.next());
                PgException open = assertThrows(PgException.class, () -> pipeline.queue("SELECT 1"));
                assertTrue(open.getMessage().contains("open"), open.getMessage());
                assertThrows(PgException.class, pipeline::sync);
                assertThrows(PgException.class, pipeline::flush);
            }
            // Closed stream: the pipeline is usable again.
            script.expect(PipelineScript.Outcome.command("INSERT 0 1"));
            PgPipelineStatement insert = pipeline.queue("INSERT INTO t (v) VALUES (1)");
            pipeline.sync();
            try (PgResultStream rs = insert.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
        }
        assertReusable(connection, script);
    }

    @Test
    void closingWithAnUnflushedTailSendsNothing() {
        PipelineScript script = new PipelineScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        PgPipelineStatement never;
        try (PgPipeline pipeline = connection.pipeline()) {
            never = pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(1));
        }
        assertEquals(0, script.frames.length(), "nothing was flushed, so the server saw no frames");
        PgException abandoned = assertThrows(PgException.class, never::results);
        assertTrue(abandoned.getMessage().contains("never flushed"), abandoned.getMessage());
        assertReusable(connection, script);
    }

    @Test
    void consecutiveIdenticalStatementsReuseOneParse() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(1));
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(2));
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(3));
            pipeline.sync();
            pipeline.flush();
        }
        // One Parse for the whole run; each following statement re-Binds the unnamed statement.
        assertEquals(1, script.parses, "three identical statements in one section share one Parse");
        assertTrue(
                script.frames.toString().startsWith("PBDEBDEBDES"),
                "parse once, then bind/describe/execute per statement: " + script.frames);
    }

    @Test
    void namedCacheReusesOneParseAcrossSyncBoundaries() {
        // The default (named-statement) cache prepares each SQL once and reuses it for the whole
        // pipeline, including across Sync boundaries.
        PipelineScript script = new PipelineScript()
                .expect(PipelineScript.Outcome.command("INSERT 0 1"), PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(1));
            pipeline.sync();
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(2));
            pipeline.sync();
            pipeline.flush();
        }
        assertEquals(1, script.parses, "a named statement is parsed once and reused across the Sync");
    }

    @Test
    void unnamedPathReparsesAcrossASyncBoundary() {
        // Under UNNAMED_ONLY the pipeline uses the unnamed statement, whose reuse cannot cross a Sync
        // (a Parse survives only until the next Parse, and a failed Parse never loaded it), so each
        // section re-parses even identical SQL.
        PipelineScript script = new PipelineScript()
                .expect(PipelineScript.Outcome.command("INSERT 0 1"), PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(
                new MockServer().onMessage(script),
                PgConnectionConfig.builder()
                        .host("h")
                        .user("app")
                        .database("appdb")
                        .queryMode(QueryMode.UNNAMED_ONLY)
                        .build());

        try (PgPipeline pipeline = connection.pipeline()) {
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(1));
            pipeline.sync();
            pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(2));
            pipeline.sync();
            pipeline.flush();
        }
        assertEquals(2, script.parses, "the unnamed statement re-parses in each section");
    }

    @Test
    void flushPushesWorkAndBuffersResultsBeforeAnyRead() {
        PipelineScript script = new PipelineScript().expect(PipelineScript.Outcome.rows("SELECT 1", "early"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement select = pipeline.queue("SELECT v FROM t");
            pipeline.sync();
            pipeline.flush();
            assertEquals(1, script.syncs, "flush wrote the queued section");

            try (PgResultStream rs = select.results()) {
                assertTrue(rs.next());
                assertEquals("early", rs.currentRow().getString(1));
                assertFalse(rs.next());
            }
        }
        assertReusable(connection, script);
    }

    @Test
    void queueTimeEncodeFailureLeavesEarlierStatementsAndThePipelineUsable() {
        PipelineScript script = new PipelineScript()
                .expect(PipelineScript.Outcome.command("INSERT 0 1"), PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));
        connection.registerCodec(new EncodeBombCodec());

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement before = pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(1));

            PgException boom = assertThrows(
                    PgException.class,
                    () -> pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(new EncodeBomb())));
            assertTrue(boom.getMessage().contains("boom at encode"), boom.getMessage());

            // The failed statement's partial bytes were truncated; earlier and later ones run.
            PgPipelineStatement after = pipeline.queue("INSERT INTO t (v) VALUES ($1)", List.of(2));
            pipeline.sync();
            try (PgResultStream rs = before.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
            try (PgResultStream rs = after.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
        }
        // All three statements share one SQL, so the section sends a single Parse (before parses;
        // after reuses the still-loaded unnamed statement) and the bombed statement -- truncated at
        // its Bind -- contributes no frames at all: PBDE (before) + BDE (after, reused) + S.
        assertEquals(1, script.parses, "same-SQL statements share one Parse; the bombed one added none");
        assertTrue(
                script.frames.toString().startsWith("PBDEBDES"),
                "the bombed statement was truncated and after reused the parse: " + script.frames);
        assertReusable(connection, script);
    }

    @Test
    void simpleQueryModeRejectsPipelines() {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .queryMode(QueryMode.SIMPLE)
                .build();
        CoreConnection connection = connect(new MockServer().onMessage((s, f) -> {}), config);

        PgException rejected = assertThrows(PgException.class, connection::pipeline);
        assertTrue(rejected.getMessage().contains("SIMPLE"), rejected.getMessage());
    }

    @Test
    void pipelineHoldsTheConnectionBusy() {
        PipelineScript script = new PipelineScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgException busy = assertThrows(PgException.class, () -> connection.execute("SELECT 1", List.of()));
            assertTrue(busy.getMessage().contains("busy"), busy.getMessage());
            assertThrows(PgException.class, connection::pipeline);
        }
        assertReusable(connection, script);
    }

    @Test
    void queueingIntoAFailedOpenSectionResolvesAsSkippedWithoutSending() {
        PipelineScript script = new PipelineScript().expect(PipelineScript.Outcome.error("22012"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement bad = pipeline.queue("SELECT 1/0");
            PgException failure = assertThrows(PgException.class, bad::results);
            assertEquals("22012", failure.sqlState());
            int framesAfterFailure = script.frames.length();

            // The recovery Sync already closed the failed section, so this lands in a fresh one.
            script.expect(PipelineScript.Outcome.command("INSERT 0 1"));
            PgPipelineStatement next = pipeline.queue("INSERT INTO t (v) VALUES (1)");
            pipeline.sync();
            try (PgResultStream rs = next.results()) {
                assertEquals(1, rs.summary().affectedRowsOrElse(-1));
            }
            assertTrue(script.frames.length() > framesAfterFailure);
        }
        assertReusable(connection, script);
    }

    @Test
    void bulkBindResolvesOneCountPerSetWithASingleParse() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.command("INSERT 0 2"),
                        PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineBatch bulk = pipeline.queueBatch(
                    "INSERT INTO t (v) VALUES ($1)", List.of(new Object[] {1}, new Object[] {2}, new Object[] {3}));
            pipeline.sync();
            assertArrayEquals(new long[] {1, 2, 1}, bulk.counts());
        }
        assertEquals(1, script.parses, "one type profile means one Parse");
        assertEquals(1, script.syncs);
        assertTrue(script.frames.toString().startsWith("PBEBEBES"), script.frames.toString());
        assertReusable(connection, script);
    }

    @Test
    void bulkBindFailureCarriesThePrefixCounts() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.error("23505"),
                        PipelineScript.Outcome.command("DISCARDED"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineBatch bulk = pipeline.queueBatch(
                    "INSERT INTO t (id) VALUES ($1)", List.of(new Object[] {1}, new Object[] {1}, new Object[] {2}));
            pipeline.sync();
            PgBatchException failure = assertThrows(PgBatchException.class, bulk::counts);
            assertEquals("23505", failure.sqlState());
            assertArrayEquals(new long[] {1}, failure.updateCounts(), "only the completed prefix is reported");
        }
        assertReusable(connection, script);
    }

    @Test
    void bulkBindSplitsTypeProfilesIntoSeparateParses() {
        PipelineScript script = new PipelineScript()
                .expect(PipelineScript.Outcome.command("INSERT 0 1"), PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            // Integer (int4) then Long (int8): each profile must parse under its own OIDs (A9-F2).
            PgPipelineBatch bulk =
                    pipeline.queueBatch("INSERT INTO t (v) VALUES ($1)", List.of(new Object[] {1}, new Object[] {2L}));
            pipeline.sync();
            assertArrayEquals(new long[] {1, 1}, bulk.counts());
        }
        assertEquals(2, script.parses, "each type profile is parsed separately");
        assertReusable(connection, script);
    }

    @Test
    void bulkBindRejectsRowReturningSets() {
        PipelineScript script = new PipelineScript()
                .expect(PipelineScript.Outcome.command("INSERT 0 1"), PipelineScript.Outcome.rows("SELECT 1", "oops"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineBatch bulk = pipeline.queueBatch(
                    "INSERT INTO t (v) VALUES ($1) RETURNING v", List.of(new Object[] {1}, new Object[] {2}));
            pipeline.sync();
            PgBatchException failure = assertThrows(PgBatchException.class, bulk::counts);
            assertEquals("0100E", failure.sqlState());
            assertArrayEquals(new long[] {1}, failure.updateCounts());
        }
        assertReusable(connection, script);
    }

    @Test
    void bulkBindInterleavesWithStatements() {
        PipelineScript script = new PipelineScript()
                .expect(
                        PipelineScript.Outcome.rows("SELECT 1", "before"),
                        PipelineScript.Outcome.command("INSERT 0 1"),
                        PipelineScript.Outcome.command("INSERT 0 1"));
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineStatement select = pipeline.queue("SELECT v FROM t");
            PgPipelineBatch bulk =
                    pipeline.queueBatch("INSERT INTO t (v) VALUES ($1)", List.of(new Object[] {1}, new Object[] {2}));
            pipeline.sync();

            try (PgResultStream rs = select.results()) {
                assertTrue(rs.next());
                assertEquals("before", rs.currentRow().getString(1));
            }
            assertArrayEquals(new long[] {1, 1}, bulk.counts());
        }
        assertReusable(connection, script);
    }

    @Test
    void emptyBulkBindResolvesImmediately() {
        PipelineScript script = new PipelineScript();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgPipeline pipeline = connection.pipeline()) {
            PgPipelineBatch bulk = pipeline.queueBatch("INSERT INTO t (v) VALUES ($1)", List.of());
            assertArrayEquals(new long[0], bulk.counts());
        }
        assertEquals(0, script.frames.length(), "an empty bulk sends nothing");
        assertReusable(connection, script);
    }

    /** A value whose codec resolves by class but fails at write-through encode time. */
    private static final class EncodeBomb {}

    private static final class EncodeBombCodec implements org.postgresql.client.core.codec.Codec<EncodeBomb> {
        @Override
        public Class<EncodeBomb> javaType() {
            return EncodeBomb.class;
        }

        @Override
        public int[] oids() {
            return new int[] {org.postgresql.client.protocol.Oids.TEXT};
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
}
