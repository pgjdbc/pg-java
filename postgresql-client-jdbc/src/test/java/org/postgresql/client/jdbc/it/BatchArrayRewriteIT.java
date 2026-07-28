package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * End-to-end coverage of {@code rewriteBatchUsingArrays} (ADR-0014) against a real PostgreSQL: a
 * matching INSERT batch is executed as a single {@code unnest(...)} statement, and a non-matching
 * batch falls back to the per-element loop. Confirms both correctness and that the rewrite really is
 * one statement (an {@code AFTER INSERT ... FOR EACH STATEMENT} trigger fires exactly once).
 */
class BatchArrayRewriteIT extends AbstractJdbcPostgresIT {

    private static Connection connectWithRewrite() throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", pgUser());
        props.setProperty("password", pgPassword());
        props.setProperty("sslmode", "disable");
        props.setProperty("allowUnencryptedPasswordAuth", "true");
        props.setProperty("rewriteBatchUsingArrays", "on");
        return DriverManager.getConnection(jdbcUrl(), props);
    }

    @Test
    void rewrittenBatchInsertsAllRowsAsOneStatement() throws SQLException {
        // The rewrite needs multi-argument unnest (9.4+); older servers fall back to the
        // per-element loop, so the one-statement assertion below cannot hold there.
        assumeServerAtLeast("the array batch rewrite (multi-argument unnest)", 9, 4);
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS batch_rw");
            s.execute("DROP TABLE IF EXISTS batch_rw_stmts");
            s.execute("CREATE TABLE batch_rw (id int primary key, name text)");
            s.execute("CREATE TABLE batch_rw_stmts (n int)");
            s.execute("INSERT INTO batch_rw_stmts VALUES (0)");
            s.execute("CREATE OR REPLACE FUNCTION batch_rw_bump() RETURNS trigger LANGUAGE plpgsql AS "
                    + "$$ BEGIN UPDATE batch_rw_stmts SET n = n + 1; RETURN NULL; END; $$");
            // EXECUTE PROCEDURE rather than EXECUTE FUNCTION: both are accepted on 11+, and
            // only the former parses on older servers in the version matrix.
            s.execute("CREATE TRIGGER batch_rw_t AFTER INSERT ON batch_rw "
                    + "FOR EACH STATEMENT EXECUTE PROCEDURE batch_rw_bump()");

            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_rw (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 5; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "row" + i);
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1, 1, 1}, ps.executeBatch());
            }

            try (ResultSet rs = s.executeQuery("SELECT id, name FROM batch_rw ORDER BY id")) {
                for (int i = 1; i <= 5; i++) {
                    assertTrue(rs.next());
                    assertEquals(i, rs.getInt(1));
                    assertEquals("row" + i, rs.getString(2));
                }
                assertFalse(rs.next());
            }

            // The statement-level trigger fired once: the five rows went in as a single INSERT.
            try (ResultSet rs = s.executeQuery("SELECT n FROM batch_rw_stmts")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    @Test
    void failedRewrittenBatchIsClearedNotRetried() throws SQLException {
        // The rewrite needs multi-argument unnest (9.4+); the fallback per-element path already
        // clears on failure, so pin the rewrite path here to exercise the F1 fix (N1.12 F1).
        assumeServerAtLeast("the array batch rewrite (multi-argument unnest)", 9, 4);
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS batch_rw_fail");
            s.execute("CREATE TABLE batch_rw_fail (id int primary key, name text)");
            s.execute("INSERT INTO batch_rw_fail VALUES (2, 'pre')");

            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_rw_fail (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 3; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "row" + i);
                    ps.addBatch();
                }
                // The rewritten single INSERT hits the pre-existing id=2 duplicate key and fails
                // as one statement.
                assertThrows(SQLException.class, ps::executeBatch);

                // The failed batch must not survive: a second executeBatch runs an empty batch
                // (nothing to do) rather than retrying the three already-attempted rows.
                assertArrayEquals(new int[0], ps.executeBatch());
            }

            // The rewrite is all-or-nothing, so none of the batch rows landed; only the pre-row.
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM batch_rw_fail")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    @Test
    void nonMatchingBatchFallsBackAndStillInserts() throws SQLException {
        // An all-null column makes the planner decline; the batch must still insert via the loop.
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS batch_rw_fb");
            s.execute("CREATE TABLE batch_rw_fb (id int, name text)");

            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_rw_fb (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 3; i++) {
                    ps.setInt(1, i);
                    ps.setNull(2, Types.VARCHAR); // name is null in every row -> rewrite declines
                    ps.addBatch();
                }
                assertEquals(3, ps.executeBatch().length);
            }

            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM batch_rw_fb WHERE name IS NULL")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }
        }
    }

    /**
     * Repeated batches of different sizes on one prepared statement. The rewritten SQL is lexed once
     * and reused across executeBatch calls (N5.7), which is only sound because an array rewrite's text
     * does not vary with the batch size -- a cache keyed wrongly would replay the first batch's shape.
     */
    @Test
    void repeatedBatchesOfDifferentSizesReuseTheStatement() throws SQLException {
        assumeServerAtLeast("the array batch rewrite (multi-argument unnest)", 9, 4);
        try (Connection c = connectWithRewrite();
                Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS batch_rw_reuse");
            s.execute("CREATE TABLE batch_rw_reuse (id int primary key, name text)");

            try (PreparedStatement ps = c.prepareStatement("INSERT INTO batch_rw_reuse (id, name) VALUES (?, ?)")) {
                for (int i = 1; i <= 3; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "first" + i);
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1}, ps.executeBatch());

                // A second, differently sized batch on the same statement.
                for (int i = 4; i <= 10; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "second" + i);
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1, 1, 1, 1, 1}, ps.executeBatch());

                // And a single-row one, the size most likely to expose a stale plan.
                ps.setInt(1, 11);
                ps.setString(2, "third11");
                ps.addBatch();
                assertArrayEquals(new int[] {1}, ps.executeBatch());
            }

            try (ResultSet rs = s.executeQuery("SELECT count(*), max(id) FROM batch_rw_reuse")) {
                assertTrue(rs.next());
                assertEquals(11, rs.getInt(1));
                assertEquals(11, rs.getInt(2));
            }
            try (ResultSet rs = s.executeQuery("SELECT name FROM batch_rw_reuse WHERE id = 7")) {
                assertTrue(rs.next());
                assertEquals("second7", rs.getString(1));
            }
            s.execute("DROP TABLE batch_rw_reuse");
        }
    }
}
