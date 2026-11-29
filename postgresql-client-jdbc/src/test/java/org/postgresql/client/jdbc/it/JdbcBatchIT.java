package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Batch execution semantics against a real server (C23.13, analysis-005 F2): counts, failure
 * behavior (full-length counts with EXECUTE_FAILED for uncommitted entries, batch cleared so a retry
 * cannot re-run entries), and generated keys accumulated across the whole batch.
 */
class JdbcBatchIT extends AbstractJdbcPostgresIT {

    @Test
    void statementBatchRunsAllEntriesAndReportsCounts() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b1 (v text)");
            st.addBatch("insert into b1 (v) values ('a')");
            st.addBatch("insert into b1 (v) values ('b'), ('c')");
            assertArrayEquals(new int[] {1, 2}, st.executeBatch());
            // The batch is consumed: a second run executes nothing.
            assertArrayEquals(new int[0], st.executeBatch());
        }
    }

    @Test
    void failedStatementBatchReportsPrefixCountsAndDoesNotRerunOnRetry() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2 (id int primary key)");
            st.addBatch("insert into b2 (id) values (1)");
            st.addBatch("insert into b2 (id) values (1)"); // duplicate key
            st.addBatch("insert into b2 (id) values (2)");
            BatchUpdateException e = assertThrows(BatchUpdateException.class, st::executeBatch);
            assertEquals("23505", e.getSQLState());
            // Pipelined statement batches run each window as one implicit transaction (ADR-0019);
            // all three entries fall in one window, so the duplicate-key failure rolls the whole
            // window back (window-atomic, matching the prepared batch's N5.2 chunk-atomic contract).
            // The JDBC contract still reports one count per entry over the full batch length: with the
            // window rolled back and nothing committed, every entry is EXECUTE_FAILED. Nothing after
            // the failing window ever runs: the next window is queued only after this one's results
            // were read.
            assertArrayEquals(
                    new int[] {Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED},
                    e.getUpdateCounts());
            // The failed batch was cleared: retrying must not re-run any entry.
            assertArrayEquals(new int[0], st.executeBatch());
            try (ResultSet rs = st.executeQuery("select count(*) from b2")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }

    @Test
    void multiStatementBatchEntriesFallBackToTheSequentialLoop() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2m (id int)");
            // A multi-statement entry cannot Parse over the extended protocol; the batch runs on
            // the legacy per-entry simple-query loop (ADR-0019), whose counts reflect the entry's
            // first result.
            st.addBatch("insert into b2m (id) values (1); insert into b2m (id) values (2)");
            st.addBatch("insert into b2m (id) values (3)");
            int[] counts = st.executeBatch();
            assertEquals(2, counts.length);
            try (ResultSet rs = st.executeQuery("select count(*) from b2m")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }
        }
    }

    @Test
    void statementBatchUnderSimpleQueryModeRunsSequentially() throws Exception {
        // SIMPLE query mode has no extended-query messages to pipeline, so a statement batch must
        // fall back to the per-entry loop instead of routing through the (rejected) pipeline.
        Properties props = new Properties();
        props.setProperty("user", pgUser());
        props.setProperty("password", pgPassword());
        props.setProperty("sslmode", "disable");
        props.setProperty("allowUnencryptedPasswordAuth", "true");
        props.setProperty("preferQueryMode", "simple");
        try (Connection conn = DriverManager.getConnection(jdbcUrl(), props);
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2s (v text)");
            st.addBatch("insert into b2s (v) values ('a')");
            st.addBatch("insert into b2s (v) values ('b'), ('c')");
            assertArrayEquals(new int[] {1, 2}, st.executeBatch());
            try (ResultSet rs = st.executeQuery("select count(*) from b2s")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }
        }
    }

    @Test
    void statementBatchWindowFailingAtCommitReportsFailure() throws Exception {
        // The window's entries all report CommandComplete, but a DEFERRABLE INITIALLY DEFERRED
        // constraint fires at the window's implicit COMMIT. The batch must surface that as a
        // failure -- not silently return success counts for a window that rolled back.
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2d "
                    + "(id int, constraint b2d_uq unique (id) deferrable initially deferred)");
            st.addBatch("insert into b2d (id) values (1)");
            st.addBatch("insert into b2d (id) values (1)"); // duplicate, deferred to COMMIT
            BatchUpdateException e = assertThrows(BatchUpdateException.class, st::executeBatch);
            assertEquals("23505", e.getSQLState());
            // The window rolled back at COMMIT, so its two entries are both EXECUTE_FAILED (reported
            // over the full batch length per the JDBC contract).
            assertArrayEquals(
                    new long[] {Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED}, e.getLargeUpdateCounts());
            try (ResultSet rs = st.executeQuery("select count(*) from b2d")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
            // The connection stays usable for a fresh batch.
            st.addBatch("insert into b2d (id) values (5)");
            assertArrayEquals(new int[] {1}, st.executeBatch());
        }
    }

    @Test
    void rowReturningStatementBatchEntryIsToleratedWithZeroCount() throws Exception {
        // JDBC permits rejecting result-set entries, but the drop-in target (pgjdbc) tolerates
        // them -- rows discarded, count 0 (pgjdbc-suite BatchExecuteTest.testSelectInBatch).
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2r (id int)");
            st.addBatch("insert into b2r (id) values (1)");
            st.addBatch("select id from b2r");
            assertArrayEquals(new int[] {1, 0}, st.executeBatch());
        }
    }

    @Test
    void rowReturningEntryMidWindowReportsZeroAmongRealCounts() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2c (id int)");
            st.addBatch("insert into b2c (id) values (1)");
            st.addBatch("select id from b2c"); // row-returning, mid-window: discarded, count 0
            st.addBatch("insert into b2c (id) values (2)");
            assertArrayEquals(new long[] {1, 0, 1}, st.executeLargeBatch());
            try (ResultSet rs = st.executeQuery("select count(*) from b2c")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
        }
    }

    @Test
    void serverErrorAfterARowReturningEntryRollsTheWholeWindowBack() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2e (id int primary key)");
            st.addBatch("insert into b2e (id) values (1)");
            st.addBatch("select id from b2e"); // row-returning
            st.addBatch("insert into b2e (id) values (1)"); // duplicate key -> server error
            BatchUpdateException e = assertThrows(BatchUpdateException.class, st::executeBatch);
            // The server error wins over the row-returning signal: the whole window rolled back, so
            // nothing committed and every entry (including the SELECT) is EXECUTE_FAILED across the
            // full batch length.
            assertEquals("23505", e.getSQLState());
            assertArrayEquals(
                    new long[] {Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED},
                    e.getLargeUpdateCounts());
            try (ResultSet rs = st.executeQuery("select count(*) from b2e")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }

    @Test
    void rowReturningEntryFailingMidExecuteRollsTheWholeWindowBack() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement()) {
            st.execute("create temporary table b2f (id int)");
            st.addBatch("insert into b2f (id) values (1)");
            st.addBatch("insert into b2f (id) values (2)");
            // Row-returning AND failing mid-execute: the RowDescription arrives, then the execute
            // errors (division by zero over the empty aggregate). The server error must win over
            // the "returned a result set" outcome -- the window rolled back (pgjdbc-suite
            // BatchFailureTest, FAIL_VIA_SELECT_RUNTIME).
            st.addBatch("select 0/count(*) where 1=2");
            BatchUpdateException e = assertThrows(BatchUpdateException.class, st::executeBatch);
            assertEquals("22012", e.getSQLState());
            assertArrayEquals(
                    new long[] {Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED},
                    e.getLargeUpdateCounts());
            try (ResultSet rs = st.executeQuery("select count(*) from b2f")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
        }
    }

    @Test
    void preparedBatchClearsParametersBatchOnFailure() throws Exception {
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create temporary table b3 (id int primary key)");
            }
            try (PreparedStatement ps = conn.prepareStatement("insert into b3 (id) values (?)")) {
                ps.setInt(1, 1);
                ps.addBatch();
                ps.setInt(1, 1); // duplicate key
                ps.addBatch();
                // Pipelined batches run each window as one implicit transaction (N5.2); both entries
                // fall in one window, so the duplicate-key failure rolls the whole window back
                // (chunk-atomic). Per the JDBC contract the counts span the full batch length; with
                // nothing committed both entries are EXECUTE_FAILED.
                BatchUpdateException e = assertThrows(BatchUpdateException.class, ps::executeBatch);
                assertArrayEquals(new int[] {Statement.EXECUTE_FAILED, Statement.EXECUTE_FAILED}, e.getUpdateCounts());
                // The failed batch was cleared: retrying must not re-run the entries.
                assertArrayEquals(new int[0], ps.executeBatch());
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select count(*) from b3")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1)); // the whole window rolled back
            }
        }
    }

    @Test
    void largePipelinedBatchSpansWindowsAndReportsEveryCount() throws Exception {
        // More entries than one pipeline window, so the batch streams across several windows (N5.2)
        // and every entry's count must still come back in order.
        int n = 400;
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create temporary table bp1 (id int primary key)");
            }
            try (PreparedStatement ps = conn.prepareStatement("insert into bp1 (id) values (?)")) {
                for (int i = 0; i < n; i++) {
                    ps.setInt(1, i);
                    ps.addBatch();
                }
                int[] counts = ps.executeBatch();
                assertEquals(n, counts.length);
                for (int c : counts) {
                    assertEquals(1, c);
                }
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select count(*) from bp1")) {
                assertTrue(rs.next());
                assertEquals(n, rs.getInt(1));
            }
        }
    }

    @Test
    void pipelinedBatchOfWideRowsChunksByBytesWithoutDeadlock() throws Exception {
        // Rows large enough that their bound bytes exceed the per-window byte budget, so the batch is
        // chunked by bytes (not just item count). This must complete (no write/read deadlock) and
        // insert every row exactly once.
        int n = 100;
        String wide = "x".repeat(100 * 1024); // 100 KiB per row -> >8 MiB total, several byte-bound windows
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create temporary table bp3 (id int primary key, v text)");
            }
            try (PreparedStatement ps = conn.prepareStatement("insert into bp3 (id, v) values (?, ?)")) {
                for (int i = 0; i < n; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, wide);
                    ps.addBatch();
                }
                int[] counts = ps.executeBatch();
                assertEquals(n, counts.length);
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select count(*), min(length(v)), max(length(v)) from bp3")) {
                assertTrue(rs.next());
                assertEquals(n, rs.getInt(1));
                assertEquals(100 * 1024, rs.getInt(2));
                assertEquals(100 * 1024, rs.getInt(3));
            }
        }
    }

    @Test
    void pipelinedBatchFailureCommitsPriorWindowsAndLeavesConnectionUsable() throws Exception {
        // A duplicate key well past the first window fails its (rolled-back) window, but earlier
        // fully-committed windows persist. The counts span the full batch length (JDBC contract): the
        // committed entries carry real counts and the rolled-back/never-run tail is EXECUTE_FAILED, so
        // the number of committed entries must match exactly the rows that committed, and the
        // connection must remain usable afterward.
        int n = 400;
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create temporary table bp2 (id int primary key)");
            }
            try (PreparedStatement ps = conn.prepareStatement("insert into bp2 (id) values (?)")) {
                for (int i = 0; i < n; i++) {
                    ps.setInt(1, i == 300 ? 0 : i); // a duplicate of id 0 at position 300
                    ps.addBatch();
                }
                BatchUpdateException e = assertThrows(BatchUpdateException.class, ps::executeBatch);
                assertEquals("23505", e.getSQLState());
                int[] counts = e.getUpdateCounts();
                assertEquals(n, counts.length, "counts cover the whole batch");
                int committed = 0;
                for (int c : counts) {
                    if (c != Statement.EXECUTE_FAILED) {
                        committed++;
                    }
                }
                assertTrue(committed > 0, "prior windows must commit");
                assertTrue(committed < n, "the failing window must not all commit");
                try (Statement st = conn.createStatement();
                        ResultSet rs = st.executeQuery("select count(*) from bp2")) {
                    assertTrue(rs.next());
                    // The committed (non-EXECUTE_FAILED) entries are exactly the rows that committed
                    // (pipelining preserves the count/commit invariant across windows).
                    assertEquals(committed, rs.getInt(1));
                }
                // Batch was cleared and the connection is still usable for a fresh statement.
                assertArrayEquals(new int[0], ps.executeBatch());
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    @Test
    void preparedBatchAccumulatesGeneratedKeysAcrossEntries() throws Exception {
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create temporary table b4 (id serial primary key, v text)");
            }
            try (PreparedStatement ps =
                    conn.prepareStatement("insert into b4 (v) values (?)", Statement.RETURN_GENERATED_KEYS)) {
                for (String v : new String[] {"a", "b", "c"}) {
                    ps.setString(1, v);
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1}, ps.executeBatch());
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    for (int expected = 1; expected <= 3; expected++) {
                        assertTrue(keys.next(), "key row " + expected);
                        assertEquals(expected, keys.getInt("id"));
                    }
                    assertFalse(keys.next());
                }
            }
        }
    }

    @Test
    void generatedKeysOfSucceededEntriesSurviveAMidBatchFailure() throws Exception {
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("create temporary table b5 (id serial primary key, v text unique)");
            }
            try (PreparedStatement ps =
                    conn.prepareStatement("insert into b5 (v) values (?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, "a");
                ps.addBatch();
                ps.setString(1, "a"); // unique violation
                ps.addBatch();
                assertThrows(BatchUpdateException.class, ps::executeBatch);
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    assertEquals(1, keys.getInt("id"));
                    assertFalse(keys.next());
                }
            }
        }
    }

    @Test
    void pipelinedBatchFailureInsideBeginUnderAutocommitReportsEveryEntryFailed() throws Exception {
        // Autocommit is on, but the caller opened a transaction block: the windows that synced before
        // the failure are rolled back with it, so none of their counts or keys may be reported.
        int n = 400;
        try (Connection setup = connect();
                Statement st = setup.createStatement()) {
            st.execute("drop table if exists bp3");
            st.execute("create table bp3 (id serial primary key, v int unique)");
        }
        try (Connection conn = connect()) {
            try (Statement st = conn.createStatement()) {
                st.execute("begin");
            }
            try (PreparedStatement ps =
                    conn.prepareStatement("insert into bp3 (v) values (?)", Statement.RETURN_GENERATED_KEYS)) {
                for (int i = 0; i < n; i++) {
                    ps.setInt(1, i == 300 ? 0 : i);
                    ps.addBatch();
                }
                BatchUpdateException e = assertThrows(BatchUpdateException.class, ps::executeBatch);
                for (int c : e.getUpdateCounts()) {
                    assertEquals(Statement.EXECUTE_FAILED, c);
                }
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    assertFalse(keys.next());
                }
            }
        }
        // Closing the connection ends the failed transaction block; nothing it held is committed.
        try (Connection check = connect();
                Statement st = check.createStatement()) {
            try (ResultSet rs = st.executeQuery("select count(*) from bp3")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
            st.execute("drop table bp3");
        }
    }
}
