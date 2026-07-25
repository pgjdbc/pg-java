package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgBatchException;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgPipeline;
import org.postgresql.client.core.PgPipelineBatch;
import org.postgresql.client.core.PgPipelineStatement;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.QueryMode;

/**
 * The general pipelining API (ADR-0019, C11.4/N6.4) against a real PostgreSQL: heterogeneous
 * DDL/DML/SELECT pipelines, autocommit section commit/rollback verified in-table,
 * explicit-transaction abort (25P02) semantics, the write/read deadlock stress (wide binds out
 * and wide rows back, both beyond the 64 KiB window budget), the bulk-bind form, UNNAMED_ONLY
 * mode, and connection reusability after errors and abandoned pipelines.
 */
class PipelineIT extends AbstractPostgresIT {

    private static CoreConnection connect() {
        return PgConnections.connect(connectionConfig().build());
    }

    private static long countRows(CoreConnection connection, String table) {
        try (PgResultStream rs = connection.execute("select count(*) from " + table, List.of())) {
            assertTrue(rs.next());
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void heterogeneousStatementsPipelineAndReadInOrder() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl1 (id int primary key, v text)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                PgPipelineStatement insert1 =
                        pipeline.queue("insert into pl1 (id, v) values ($1, $2)", List.of(1, "a"));
                PgPipelineStatement insert2 =
                        pipeline.queue("insert into pl1 (id, v) values ($1, $2)", List.of(2, "b"));
                PgPipelineStatement select = pipeline.queue("select v from pl1 order by id");
                PgPipelineStatement update = pipeline.queue("update pl1 set v = v || '!'");
                pipeline.sync();

                try (PgResultStream rs = insert1.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
                try (PgResultStream rs = insert2.results()) {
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
                    assertEquals(2, rs.summary().affectedRowsOrElse(-1));
                }
            }
            assertEquals(2, countRows(connection, "pl1"));
        }
    }

    @Test
    void repeatedIdenticalStatementsReuseTheParsedStatement() {
        // Consecutive identical statements in one section skip the redundant Parse (the server keeps
        // the unnamed statement parsed and each re-Binds it); every one must still bind its own
        // parameters. An interleaved different statement forces a re-Parse, then back again.
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl10 (id int primary key, v text)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                List<PgPipelineStatement> inserts = new ArrayList<>();
                for (int i = 0; i < 50; i++) {
                    inserts.add(pipeline.queue("insert into pl10 (id, v) values ($1, $2)", List.of(i, "v" + i)));
                }
                PgPipelineStatement count = pipeline.queue("select count(*) from pl10"); // re-Parse
                PgPipelineStatement more =
                        pipeline.queue("insert into pl10 (id, v) values ($1, $2)", List.of(1000, "x")); // re-Parse
                pipeline.sync();

                for (PgPipelineStatement insert : inserts) {
                    try (PgResultStream rs = insert.results()) {
                        assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                    }
                }
                try (PgResultStream rs = count.results()) {
                    assertTrue(rs.next());
                    assertEquals(50, rs.currentRow().getLong(1)); // the 50 inserts, same uncommitted tx
                }
                try (PgResultStream rs = more.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
            }
            assertEquals(51, countRows(connection, "pl10"));
            // A statement that skipped its Parse still bound its own parameters (no cross-binding).
            try (PgResultStream rs = connection.execute("select v from pl10 where id = 25", List.of())) {
                assertTrue(rs.next());
                assertEquals("v25", rs.currentRow().getString(1));
            }
        }
    }

    @Test
    void namedCacheReusesAcrossSectionsAndSkipsDescribeOnceKnown() {
        // A row-returning statement read in section 0 caches its row shape; the same statement in a
        // later section skips the Describe and decodes against the cached metadata. The rows must
        // still come back correct and correctly typed.
        try (CoreConnection connection = connect()) {
            try (PgPipeline pipeline = connection.pipeline()) {
                PgPipelineStatement s0 = pipeline.queue("select $1::int as n, $2::text as t", List.of(1, "a"));
                pipeline.sync();
                try (PgResultStream rs = s0.results()) {
                    assertTrue(rs.next());
                    assertEquals(2, rs.metadata().columnCount());
                    assertEquals(1, rs.currentRow().getInt(1));
                    assertEquals("a", rs.currentRow().getString(2));
                }
                // New section, same statement: its shape is cached now, so no Describe is sent and
                // the handle reads against the cached metadata.
                PgPipelineStatement s1 = pipeline.queue("select $1::int as n, $2::text as t", List.of(2, "b"));
                pipeline.sync();
                try (PgResultStream rs = s1.results()) {
                    assertTrue(rs.next());
                    assertEquals(2, rs.metadata().columnCount());
                    assertEquals(2, rs.currentRow().getInt(1));
                    assertEquals("b", rs.currentRow().getString(2));
                    assertFalse(rs.next());
                }
            }
        }
    }

    @Test
    void namedStatementsAreDeallocatedSoTheNextPipelineReusesTheirNames() {
        // A pipeline names its statements pgpl_1, pgpl_2, ...; a later pipeline on the same
        // connection generates the same names. They must not collide (42P05), which they only avoid
        // if the first pipeline's statements were deallocated before the second parses them.
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl11 (id int)", List.of())
                    .close();
            for (int round = 1; round <= 3; round++) {
                try (PgPipeline pipeline = connection.pipeline()) {
                    PgPipelineStatement insert = pipeline.queue("insert into pl11 (id) values ($1)", List.of(round));
                    pipeline.sync();
                    try (PgResultStream rs = insert.results()) {
                        assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                    }
                }
            }
            assertEquals(3, countRows(connection, "pl11"));
        }
    }

    @Test
    void autocommitSectionsCommitIndependentlyAndAFailedSectionRollsBackWhole() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl2 (id int primary key)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                // Section 0: commits on its Sync.
                PgPipelineStatement committed = pipeline.queue("insert into pl2 (id) values ($1)", List.of(1));
                pipeline.sync();
                // Section 1: an insert that would succeed, then a duplicate key; the whole
                // section's implicit transaction rolls back, including the pre-failure insert.
                PgPipelineStatement rolledBack = pipeline.queue("insert into pl2 (id) values ($1)", List.of(2));
                PgPipelineStatement failing = pipeline.queue("insert into pl2 (id) values ($1)", List.of(1));
                pipeline.sync();
                // Section 2: runs normally after the error boundary.
                PgPipelineStatement afterwards = pipeline.queue("insert into pl2 (id) values ($1)", List.of(3));
                pipeline.sync();

                try (PgResultStream rs = committed.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
                // The pre-failure statement in the failing section "succeeded" at read time (its
                // CommandComplete arrived), but its work is rolled back with the section.
                try (PgResultStream rs = rolledBack.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
                PgException dup = assertThrows(PgException.class, failing::results);
                assertEquals("23505", dup.sqlState());
                try (PgResultStream rs = afterwards.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
            }
            // ids 1 and 3 committed; id 2 rolled back with its failed section.
            try (PgResultStream rs = connection.execute("select id from pl2 order by id", List.of())) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
                assertTrue(rs.next());
                assertEquals(3, rs.currentRow().getInt(1));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void skippedStatementsReportTheSectionsFirstError() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl3 (id int primary key)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                pipeline.queue("insert into pl3 (id) values ($1)", List.of(1));
                PgPipelineStatement failing = pipeline.queue("insert into pl3 (id) values ($1)", List.of(1));
                PgPipelineStatement skipped = pipeline.queue("insert into pl3 (id) values ($1)", List.of(2));
                pipeline.sync();

                PgException dup = assertThrows(PgException.class, failing::results);
                assertEquals("23505", dup.sqlState());
                PgException skip = assertThrows(PgException.class, skipped::results);
                assertTrue(skip.getMessage().contains("skipped"), skip.getMessage());
                assertNotNull(skip.getCause());
            }
            assertEquals(0, countRows(connection, "pl3"), "the whole failed section rolled back");
        }
    }

    @Test
    void explicitTransactionAbortFailsLaterSectionsUntilRollback() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl4 (id int primary key)", List.of())
                    .close();
            connection.setAutoCommit(false);
            try (PgPipeline pipeline = connection.pipeline()) {
                pipeline.queue("insert into pl4 (id) values ($1)", List.of(1));
                PgPipelineStatement failing = pipeline.queue("insert into pl4 (id) values ($1)", List.of(1));
                pipeline.sync();
                PgPipelineStatement doomed = pipeline.queue("insert into pl4 (id) values ($1)", List.of(2));
                pipeline.sync();

                PgException dup = assertThrows(PgException.class, failing::results);
                assertEquals("23505", dup.sqlState());
                // Inside an explicit transaction the Sync does not commit/recover: the aborted
                // transaction rejects the next section with 25P02 until rollback.
                PgException aborted = assertThrows(PgException.class, doomed::results);
                assertEquals("25P02", aborted.sqlState());
            }
            connection.rollback();
            connection.setAutoCommit(true);
            assertEquals(0, countRows(connection, "pl4"));
        }
    }

    @Test
    void wideBindsAndWideRowsBothBeyondTheWindowBudgetDoNotDeadlock() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl5 (id int, pad text)", List.of())
                    .close();
            String wide = "x".repeat(200 * 1024); // ~3x the 64 KiB window budget per bind
            try (PgPipeline pipeline = connection.pipeline()) {
                List<PgPipelineStatement> inserts = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    inserts.add(pipeline.queue("insert into pl5 (id, pad) values ($1, $2)", List.of(i, wide)));
                }
                // Wide rows back: the SELECT streams ~1.6 MB while later writes keep queueing.
                PgPipelineStatement selectWide = pipeline.queue("select pad from pl5 order by id");
                for (int i = 8; i < 16; i++) {
                    inserts.add(pipeline.queue("insert into pl5 (id, pad) values ($1, $2)", List.of(i, wide)));
                }
                pipeline.sync();

                // Strict FIFO: read in queue order -- first insert wave, the SELECT, second wave.
                for (PgPipelineStatement insert : inserts.subList(0, 8)) {
                    try (PgResultStream rs = insert.results()) {
                        assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                    }
                }
                try (PgResultStream rs = selectWide.results()) {
                    int rows = 0;
                    while (rs.next()) {
                        assertEquals(wide, rs.currentRow().getString(1));
                        rows++;
                    }
                    assertEquals(8, rows, "the SELECT ran before the second wave of inserts");
                }
                for (PgPipelineStatement insert : inserts.subList(8, 16)) {
                    try (PgResultStream rs = insert.results()) {
                        assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                    }
                }
            }
            assertEquals(16, countRows(connection, "pl5"));
        }
    }

    @Test
    void bulkBindStreamsCountsAndSplitsProfiles() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl6 (v bigint)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                List<Object[]> sets = new ArrayList<>();
                for (int i = 0; i < 500; i++) {
                    sets.add(new Object[] {i});
                }
                sets.add(new Object[] {41L}); // Long: a second type profile (A9-F2 run split)
                PgPipelineBatch bulk = pipeline.queueBatch("insert into pl6 (v) values ($1)", sets);
                pipeline.sync();

                long[] counts = bulk.counts();
                assertEquals(501, counts.length);
                for (long count : counts) {
                    assertEquals(1, count);
                }
            }
            assertEquals(501, countRows(connection, "pl6"));
        }
    }

    @Test
    void bulkBindFailureReportsCompletedPrefix() {
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl7 (id int primary key)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                List<Object[]> sets = List.of(new Object[] {1}, new Object[] {2}, new Object[] {1}, new Object[] {3});
                PgPipelineBatch bulk = pipeline.queueBatch("insert into pl7 (id) values ($1)", sets);
                pipeline.sync();

                PgBatchException failure = assertThrows(PgBatchException.class, bulk::counts);
                assertEquals("23505", failure.sqlState());
                assertArrayEquals(new long[] {1, 1}, failure.updateCounts());
            }
            // One section, one implicit transaction: the failure rolled back every set.
            assertEquals(0, countRows(connection, "pl7"));
        }
    }

    @Test
    void commitTimeErrorAtSyncBoundaryKeepsConnectionUsable() {
        // A DEFERRABLE INITIALLY DEFERRED constraint fires at the implicit COMMIT, so the
        // ErrorResponse arrives at the Sync boundary with no statement in flight. The pipeline must
        // record it and recover on the following ReadyForQuery, not mark the connection broken.
        try (CoreConnection connection = connect()) {
            connection
                    .execute(
                            "create temporary table pl8 "
                                    + "(id int, constraint pl8_uq unique (id) deferrable initially deferred)",
                            List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                PgPipelineStatement first = pipeline.queue("insert into pl8 (id) values ($1)", List.of(1));
                PgPipelineStatement dup = pipeline.queue("insert into pl8 (id) values ($1)", List.of(1));
                pipeline.sync();
                // Both inserts execute without error -- the unique check is deferred to COMMIT.
                try (PgResultStream rs = first.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
                try (PgResultStream rs = dup.results()) {
                    assertEquals(1, rs.summary().affectedRowsOrElse(-1));
                }
                // close() drains the commit-time ErrorResponse at the Sync boundary; before the fix
                // this desynced and threw, breaking the connection.
            }
            // The failed COMMIT rolled the whole implicit transaction back.
            assertEquals(0, countRows(connection, "pl8"));
            // The connection is still usable for a fresh query.
            try (PgResultStream rs = connection.execute("select 1", List.of())) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void zeroColumnResultDeliversRowsWithoutNpe() {
        // A zero-column result is legal PostgreSQL: RowDescription declares no columns yet real
        // DataRows follow. The stream must expose them (a 0-column currentRow) instead of NPEing.
        assumeServerAtLeast("SELECT with an empty target list", 9, 4);
        try (CoreConnection connection = connect()) {
            try (PgPipeline pipeline = connection.pipeline()) {
                PgPipelineStatement zeroCols = pipeline.queue("select from generate_series(1, 3)");
                PgPipelineStatement after = pipeline.queue("select 7");
                pipeline.sync();

                try (PgResultStream rs = zeroCols.results()) {
                    assertEquals(0, rs.metadata().columnCount());
                    int rows = 0;
                    while (rs.next()) {
                        assertEquals(0, rs.currentRow().columnCount());
                        rows++;
                    }
                    assertEquals(3, rows);
                }
                // The following statement still reads cleanly: the zero-column rows were fully
                // consumed, so the wire stayed aligned.
                try (PgResultStream rs = after.results()) {
                    assertTrue(rs.next());
                    assertEquals(7, rs.currentRow().getInt(1));
                }
            }
        }
    }

    @Test
    void bulkBindStopsEncodingAfterAMidBulkWindowFailure() {
        // A failure observed during a mid-bulk window flush must halt encoding: the remaining sets
        // must not run in the fresh implicit transaction the recovery Sync opens. Before the fix
        // the queueing loop resumed after the recovery Sync and silently applied every later set,
        // uncounted, while the exception claimed the batch stopped at the duplicate.
        try (CoreConnection connection = connect()) {
            connection
                    .execute("create temporary table pl9 (id int primary key)", List.of())
                    .close();
            try (PgPipeline pipeline = connection.pipeline()) {
                List<Object[]> sets = new ArrayList<>();
                sets.add(new Object[] {0});
                for (int i = 1; i < 5; i++) {
                    sets.add(new Object[] {i});
                }
                sets.add(new Object[] {0}); // duplicate of set 0: a unique violation early in window 1
                // Thousands of further distinct ids spill into later windows; without the fix they
                // would be silently applied after the recovery Sync.
                for (int i = 100; i < 8000; i++) {
                    sets.add(new Object[] {i});
                }
                PgPipelineBatch bulk = pipeline.queueBatch("insert into pl9 (id) values ($1)", sets);
                pipeline.sync();

                PgBatchException failure = assertThrows(PgBatchException.class, bulk::counts);
                assertEquals("23505", failure.sqlState());
            }
            // Nothing after the failure was applied: the later-window ids never reached the server.
            assertEquals(0, countRows(connection, "pl9"));
        }
    }

    @Test
    void unnamedOnlyQueryModePipelines() {
        try (CoreConnection connection = PgConnections.connect(
                connectionConfig().queryMode(QueryMode.UNNAMED_ONLY).build())) {
            try (PgPipeline pipeline = connection.pipeline()) {
                PgPipelineStatement select = pipeline.queue("select $1::int + 1", List.of(41));
                pipeline.sync();
                try (PgResultStream rs = select.results()) {
                    assertTrue(rs.next());
                    assertEquals(42, rs.currentRow().getInt(1));
                }
            }
        }
    }

    @Test
    void connectionStaysUsableAfterErrorsAndAbandonedPipelines() {
        try (CoreConnection connection = connect()) {
            // An error with no Sync queued: the recovery Sync realigns the connection.
            try (PgPipeline pipeline = connection.pipeline()) {
                PgPipelineStatement bad = pipeline.queue("select no_such_column");
                PgException failure = assertThrows(PgException.class, bad::results);
                assertEquals("42703", failure.sqlState());
            }
            // An abandoned pipeline: queued work is discarded unsent.
            try (PgPipeline pipeline = connection.pipeline()) {
                pipeline.queue("select pg_sleep(600)");
            }
            // A pipeline abandoned mid-read with buffered and unread results.
            try (PgPipeline pipeline = connection.pipeline()) {
                pipeline.queue("select generate_series(1, 1000)");
                PgPipelineStatement second = pipeline.queue("select 2");
                pipeline.sync();
                try (PgResultStream rs = second.results()) {
                    assertTrue(rs.next());
                    assertEquals(2, rs.currentRow().getInt(1));
                }
            }
            try (PgResultStream rs = connection.execute("select 1", List.of())) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }
}
