package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.ResultSummary;

/**
 * Exercises {@code INSERT ... ON CONFLICT} (upsert) against a real PostgreSQL (ADR-0003):
 * a conflicting row can either be silently skipped ({@code DO NOTHING}) or merged
 * ({@code DO UPDATE SET ... = EXCLUDED.*}), optionally streaming the affected row back via
 * {@code RETURNING}, exactly as a plain INSERT would.
 *
 * <p>A single connection is shared across the class; each test creates its own TEMP table with a
 * distinct name so the tests stay independent on the shared session.
 */
@Timeout(60)
class UpsertOnConflictIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        // Every test here uses INSERT ... ON CONFLICT, so the whole class skips pre-9.5.
        assumeServerAtLeast("INSERT ... ON CONFLICT", 9, 5);
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** Executes a statement that returns no rows we care about (DDL/seed), draining it fully. */
    private static void exec(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            while (rs.next()) {
                // drain
            }
        }
    }

    /** Executes a parameterized statement that returns no rows we care about, draining it fully. */
    private static void exec(String sql, List<Object> params) {
        try (PgResultStream rs = connection.execute(sql, params)) {
            while (rs.next()) {
                // drain
            }
        }
    }

    /** Creates a fresh TEMP table with an int primary key and a text value column. */
    private static void createTable(String name) {
        exec("CREATE TEMP TABLE " + name + " (id int PRIMARY KEY, val text)");
    }

    /** Returns the row count of the given table. */
    private static long rowCount(String table) {
        try (PgResultStream rs = connection.execute("SELECT count(*) FROM " + table)) {
            assertTrue(rs.next(), "count query should return a row");
            return rs.currentRow().getLong(1);
        }
    }

    /** Returns the {@code val} for the given id, asserting the row exists. */
    private static String valOf(String table, int id) {
        try (PgResultStream rs = connection.execute("SELECT val FROM " + table + " WHERE id = $1", List.of(id))) {
            assertTrue(rs.next(), "expected a row with id " + id);
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void onConflictDoNothing() {
        createTable("uc1");
        exec("INSERT INTO uc1 VALUES (1,'a')");
        exec("INSERT INTO uc1 VALUES (1,'b') ON CONFLICT (id) DO NOTHING");
        assertEquals("a", valOf("uc1", 1), "DO NOTHING should leave the existing value untouched");
        assertEquals(1L, rowCount("uc1"), "no new row should have been inserted");
    }

    @Test
    void onConflictDoUpdate() {
        createTable("uc2");
        exec("INSERT INTO uc2 VALUES (1,'a')");
        exec("INSERT INTO uc2 VALUES (1,'b') ON CONFLICT (id) DO UPDATE SET val = EXCLUDED.val");
        assertEquals("b", valOf("uc2", 1), "DO UPDATE should overwrite val with EXCLUDED.val");
        assertEquals(1L, rowCount("uc2"), "the conflict should update in place, not insert");
    }

    @Test
    void onConflictDoUpdateReturning() {
        createTable("uc3");
        exec("INSERT INTO uc3 VALUES (1,'a')");
        try (PgResultStream rs = connection.execute(
                "INSERT INTO uc3 VALUES (1,'b') ON CONFLICT (id) DO UPDATE SET val = EXCLUDED.val RETURNING id, val")) {
            assertTrue(rs.next(), "the upserted row should be returned");
            assertEquals(1, rs.currentRow().getInt(1), "returned id should be the conflicting key");
            assertEquals("b", rs.currentRow().getString(2), "returned val should reflect the update");
            assertFalse(rs.next(), "only one row should be returned");
            ResultSummary s = rs.summary();
            assertEquals("INSERT", s.command(), "an upsert still reports the INSERT command tag");
        }
        assertEquals("b", valOf("uc3", 1), "the table should hold the updated value");
    }

    @Test
    void upsertInsertsWhenNoConflict() {
        createTable("uc4");
        // No existing row, so the ON CONFLICT branch is never taken and this is a plain insert.
        exec("INSERT INTO uc4 VALUES (1,'a') ON CONFLICT (id) DO UPDATE SET val = EXCLUDED.val");
        assertEquals(1L, rowCount("uc4"), "the row should have been inserted");
        assertEquals("a", valOf("uc4", 1), "the inserted value should be present");
    }

    @Test
    void onConflictWithParameters() {
        createTable("uc5");
        String sql = "INSERT INTO uc5 VALUES ($1,$2) ON CONFLICT (id) DO UPDATE SET val = EXCLUDED.val";
        exec(sql, List.<Object>of(1, "first"));
        exec(sql, List.<Object>of(1, "second"));
        assertEquals("second", valOf("uc5", 1), "the second parameterized upsert should win");
        assertEquals(1L, rowCount("uc5"), "both upserts target the same key, so only one row exists");
    }

    @Test
    void multiRowUpsert() {
        createTable("uc6");
        // A single command cannot update the same conflict target twice (Postgres raises
        // "ON CONFLICT DO UPDATE command cannot affect row a second time"), so we seed first
        // and then upsert a second multi-row batch that both updates id 2 and inserts id 3.
        exec("INSERT INTO uc6 VALUES (1,'x'),(2,'y')");
        exec("INSERT INTO uc6 VALUES (2,'y2'),(3,'z') ON CONFLICT (id) DO UPDATE SET val = EXCLUDED.val");
        assertEquals("x", valOf("uc6", 1), "id 1 was not touched by the second batch");
        assertEquals("y2", valOf("uc6", 2), "id 2 should have been updated");
        assertEquals("z", valOf("uc6", 3), "id 3 should have been inserted");
        assertEquals(3L, rowCount("uc6"), "the table should hold exactly three rows");
    }
}
