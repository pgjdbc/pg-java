package com.jackdb.pgjava.jdbc.it;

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
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * End-to-end coverage of {@code rewriteBatchUsingMultipleValues} (ADR-0016) against a real PostgreSQL:
 * an INSERT batch is executed as one multi-row {@code VALUES} statement per power-of-two chunk. Confirms
 * correctness, the chunk decomposition (a statement-level trigger fires once per chunk), the partial
 * commit across chunks on failure, and that an all-null column -- which the array rewrite declines --
 * still rewrites here.
 */
class BatchMultiValuesRewriteIT extends AbstractJdbcPostgresIT {

    private static Connection connectWithRewrite() throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", POSTGRES.getUsername());
        props.setProperty("password", POSTGRES.getPassword());
        props.setProperty("sslmode", "disable");
        props.setProperty("rewriteBatchUsingMultipleValues", "on");
        return DriverManager.getConnection(jdbcUrl(), props);
    }

    /** Creates the target table plus a statement-level INSERT counter, returning its trigger reset. */
    private static void setupCounted(Statement s) throws SQLException {
        s.execute("DROP TABLE IF EXISTS batch_mv");
        s.execute("DROP TABLE IF EXISTS batch_mv_stmts");
        s.execute("CREATE TABLE batch_mv (id int primary key, name text)");
        s.execute("CREATE TABLE batch_mv_stmts (n int)");
        s.execute("INSERT INTO batch_mv_stmts VALUES (0)");
        s.execute("CREATE OR REPLACE FUNCTION batch_mv_bump() RETURNS trigger LANGUAGE plpgsql AS "
                + "$$ BEGIN UPDATE batch_mv_stmts SET n = n + 1; RETURN NULL; END; $$");
        s.execute("CREATE TRIGGER batch_mv_t AFTER INSERT ON batch_mv "
                + "FOR EACH STATEMENT EXECUTE PROCEDURE batch_mv_bump()");
    }

    private static int statementsFired(Statement s) throws SQLException {
        try (ResultSet rs = s.executeQuery("SELECT n FROM batch_mv_stmts")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    @Test
    void aPowerOfTwoBatchIsOneMultiRowStatement() throws SQLException {
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            setupCounted(s);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_mv (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 8; i++) { // 8 = a single power-of-two chunk
                    ps.setInt(1, i);
                    ps.setString(2, "row" + i);
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1, 1, 1, 1, 1, 1}, ps.executeBatch());
            }

            try (ResultSet rs = s.executeQuery("SELECT id, name FROM batch_mv ORDER BY id")) {
                for (int i = 1; i <= 8; i++) {
                    assertTrue(rs.next());
                    assertEquals(i, rs.getInt(1));
                    assertEquals("row" + i, rs.getString(2));
                }
                assertFalse(rs.next());
            }
            assertEquals(1, statementsFired(s)); // all eight rows went in as one statement
        }
    }

    @Test
    void aNonPowerOfTwoBatchSplitsIntoPowerOfTwoChunks() throws SQLException {
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            setupCounted(s);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_mv (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 5; i++) { // 5 = 4 + 1 -> two statements
                    ps.setInt(1, i);
                    ps.setString(2, "row" + i);
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1, 1, 1}, ps.executeBatch());
            }

            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM batch_mv")) {
                assertTrue(rs.next());
                assertEquals(5, rs.getInt(1));
            }
            assertEquals(2, statementsFired(s)); // 4 + 1: two multi-row statements
        }
    }

    @Test
    void failureInAChunkKeepsEarlierChunksAndIsNotRetried() throws SQLException {
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS batch_mv_fail");
            s.execute("CREATE TABLE batch_mv_fail (id int primary key, name text)");
            s.execute("INSERT INTO batch_mv_fail VALUES (3, 'pre')"); // collides with the last chunk

            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_mv_fail (id, name) VALUES (?, ?)")) {
                // 3 rows -> chunks [2, 1]: the first chunk (ids 1,2) commits, the second (id 3) fails.
                ps.setInt(1, 1);
                ps.setString(2, "a");
                ps.addBatch();
                ps.setInt(1, 2);
                ps.setString(2, "b");
                ps.addBatch();
                ps.setInt(1, 3);
                ps.setString(2, "c");
                ps.addBatch();

                BatchUpdateException e = assertThrows(BatchUpdateException.class, ps::executeBatch);
                // Counts span the full batch length (JDBC contract): the committed chunk's 2 rows carry
                // real counts; the failing chunk's element is EXECUTE_FAILED.
                assertArrayEquals(new int[] {1, 1, Statement.EXECUTE_FAILED}, e.getUpdateCounts());

                // The failed batch must not survive: a second executeBatch runs an empty batch.
                assertArrayEquals(new int[0], ps.executeBatch());
            }

            // ids 1 and 2 from the committed chunk landed; id 3 did not (only the pre-row).
            try (ResultSet rs = s.executeQuery("SELECT id FROM batch_mv_fail ORDER BY id")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1)); // the pre-existing row, not a batch row
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void rewritesAnAllNullColumnThatTheArrayRewriteDeclines() throws SQLException {
        // Each scalar carries its own type in the multi-values form, so a column that is null across the
        // whole batch is fine -- unlike the array rewrite, which declines an all-null column.
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            setupCounted(s);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_mv (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 4; i++) { // 4 = one power-of-two chunk
                    ps.setInt(1, i);
                    ps.setNull(2, Types.VARCHAR); // name null in every row
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1, 1}, ps.executeBatch());
            }

            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM batch_mv WHERE name IS NULL")) {
                assertTrue(rs.next());
                assertEquals(4, rs.getInt(1));
            }
            assertEquals(1, statementsFired(s)); // still one multi-row statement (no fallback)
        }
    }
}
