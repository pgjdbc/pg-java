package com.jackdb.pgjava.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        props.setProperty("user", POSTGRES.getUsername());
        props.setProperty("password", POSTGRES.getPassword());
        props.setProperty("sslmode", "disable");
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
}
