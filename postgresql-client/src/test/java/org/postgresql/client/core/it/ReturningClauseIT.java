package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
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
 * Exercises the {@code RETURNING} clause against a real PostgreSQL (ADR-0003): an
 * INSERT/UPDATE/DELETE that carries {@code RETURNING} streams rows back exactly like a SELECT,
 * while still reporting its own command tag and affected-row count via {@code CommandComplete}.
 *
 * <p>A single connection is shared across the class; each test creates its own TEMP table with a
 * distinct name so the tests stay independent on the shared session.
 */
@Timeout(60)
class ReturningClauseIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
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

    /**
     * Creates a fresh TEMP table with a sequence-backed serial id and a text name column.
     * serial rather than an identity column so the RETURNING coverage runs on pre-10 servers
     * too; identity columns have their own suite ({@link GeneratedColumnsIT}).
     */
    private static void createTable(String name) {
        exec("CREATE TEMP TABLE " + name + " (id serial, name text)");
    }

    @Test
    void insertReturning() {
        createTable("ret1");
        try (PgResultStream rs = connection.execute("INSERT INTO ret1 (name) VALUES ('a') RETURNING id")) {
            assertTrue(rs.next(), "expected the returned row");
            int id = rs.currentRow().getInt(1);
            assertTrue(id > 0, "serial id should be positive, was " + id);
            assertFalse(rs.next(), "only one row should be returned");
            ResultSummary s = rs.summary();
            assertEquals("INSERT", s.command());
        }
    }

    @Test
    void insertMultipleRowsReturning() {
        createTable("ret2");
        List<Integer> ids = new ArrayList<>();
        try (PgResultStream rs = connection.execute("INSERT INTO ret2 (name) VALUES ('a'),('b'),('c') RETURNING id")) {
            while (rs.next()) {
                ids.add(rs.currentRow().getInt(1));
            }
        }
        assertEquals(3, ids.size(), "three rows were inserted");
        assertEquals(3, ids.stream().distinct().count(), "returned ids should be distinct");
        // Serial values are assigned sequentially for a single multi-row INSERT.
        int first = ids.get(0);
        assertEquals(List.of(first, first + 1, first + 2), ids, "ids should be sequential");
    }

    @Test
    void updateReturning() {
        createTable("ret3");
        exec("INSERT INTO ret3 (name) VALUES ('a'),('b'),('c')");
        int updated = 0;
        try (PgResultStream rs = connection.execute("UPDATE ret3 SET name = name || '!' RETURNING id, name")) {
            while (rs.next()) {
                String name = rs.currentRow().getString(2);
                assertTrue(name.endsWith("!"), "updated name should end with '!', was " + name);
                updated++;
            }
            assertEquals(3, updated, "all seeded rows should be returned");
            ResultSummary s = rs.summary();
            assertEquals("UPDATE", s.command());
        }
    }

    @Test
    void deleteReturning() {
        createTable("ret4");
        exec("INSERT INTO ret4 (name) VALUES ('keep'),('drop')");
        // Find the id of the row to delete so we can target it by parameter.
        int dropId;
        try (PgResultStream rs = connection.execute("SELECT id FROM ret4 WHERE name = 'drop'")) {
            assertTrue(rs.next(), "expected the seeded 'drop' row");
            dropId = rs.currentRow().getInt(1);
        }
        try (PgResultStream rs = connection.execute("DELETE FROM ret4 WHERE id = $1 RETURNING name", List.of(dropId))) {
            assertTrue(rs.next(), "the deleted row should be returned");
            assertEquals("drop", rs.currentRow().getString(1));
            assertFalse(rs.next(), "only one row should be deleted");
            ResultSummary s = rs.summary();
            assertEquals("DELETE", s.command());
        }
    }

    @Test
    void returningWithNoMatchedRows() {
        createTable("ret5");
        exec("INSERT INTO ret5 (name) VALUES ('a'),('b')");
        try (PgResultStream rs = connection.execute("UPDATE ret5 SET name = 'x' WHERE false RETURNING id")) {
            assertFalse(rs.next(), "no rows match, so nothing is returned");
            ResultSummary s = rs.summary();
            assertEquals("UPDATE", s.command());
            assertTrue(s.affectedRows().isPresent(), "UPDATE reports a row count");
            assertEquals(0L, s.affectedRows().getAsLong(), "no rows were affected");
        }
    }

    @Test
    void insertReturningStar() {
        createTable("ret6");
        try (PgResultStream rs = connection.execute("INSERT INTO ret6 (name) VALUES ('z') RETURNING *")) {
            assertTrue(rs.next(), "expected the returned row");
            assertTrue(rs.metadata().columnCount() >= 2, "RETURNING * should expose both id and name columns");
        }
    }
}
