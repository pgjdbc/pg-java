package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises PostgreSQL NULL semantics and conditional expressions against a real server:
 * coalesce/nullif, IS NULL / IS NOT NULL, CASE WHEN, IS DISTINCT FROM, greatest/least,
 * three-valued boolean logic, and NULL-propagating arithmetic (ADR-0003). Results are read
 * back through the typed boxed getters so SQL NULL surfaces as a Java {@code null}.
 */
@Timeout(60)
class NullConditionalIT extends AbstractPostgresIT {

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

    /** Runs {@code sql} and returns column 1 as a boxed Integer ({@code null} when SQL NULL). */
    private static Integer intval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    /** Runs {@code sql} and returns column 1 as a String ({@code null} when SQL NULL). */
    private static String str(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    /** Runs {@code sql} and returns column 1 as a boxed Boolean ({@code null} when SQL NULL). */
    private static Boolean boolval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getBoolean(1);
        }
    }

    @Test
    void coalesceReturnsFirstNonNull() {
        assertEquals(3, intval("SELECT coalesce(NULL, NULL, 3, 4)"));
        assertNull(intval("SELECT coalesce(NULL::int, NULL::int)"));
    }

    @Test
    void nullif() {
        assertNull(intval("SELECT nullif(5, 5)"));
        assertEquals(5, intval("SELECT nullif(5, 6)"));
    }

    @Test
    void isNullAndIsNotNull() {
        assertTrue(boolval("SELECT NULL IS NULL"));
        assertFalse(boolval("SELECT 1 IS NULL"));
        assertTrue(boolval("SELECT 1 IS NOT NULL"));
    }

    @Test
    void caseWhen() {
        assertEquals("b", str("SELECT CASE WHEN 1 > 2 THEN 'a' WHEN 2 > 1 THEN 'b' ELSE 'c' END"));
        // A CASE with no matching branch and no ELSE yields NULL.
        assertNull(intval("SELECT CASE WHEN false THEN 1 END"));
    }

    @Test
    void isDistinctFrom() {
        assertTrue(boolval("SELECT 1 IS DISTINCT FROM NULL"));
        assertFalse(boolval("SELECT NULL IS DISTINCT FROM NULL"));
        assertTrue(boolval("SELECT NULL IS NOT DISTINCT FROM NULL"));
    }

    @Test
    void greatestLeastIgnoreNulls() {
        // greatest/least skip NULL arguments rather than propagating them.
        assertEquals(3, intval("SELECT greatest(1, NULL, 3)"));
        assertEquals(2, intval("SELECT least(5, NULL, 2)"));
    }

    @Test
    void threeValuedLogic() {
        assertFalse(boolval("SELECT (NULL::boolean AND false)"));
        assertTrue(boolval("SELECT (NULL::boolean OR true)"));
        assertNull(boolval("SELECT (NULL::boolean AND true)"));
    }

    @Test
    void arithmeticWithNullIsNull() {
        assertNull(intval("SELECT 1 + NULL::int"));
    }
}
