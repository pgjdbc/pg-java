package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises explicit SQL type casts and coercions against a real PostgreSQL: text/number/bool
 * conversions, char(n) blank-padding, and the error paths where an invalid or out-of-range cast
 * raises a server error (ADR-0011, ADR-0003).
 *
 * <p>A cast of a non-constant value fails while the server produces the row (after the
 * RowDescription), so the error surfaces from {@code next()} rather than {@code close()}. The
 * failure assertions therefore fully consume the stream via {@link #consume(String)} so the row
 * is materialized and the error is observed.
 */
@Timeout(60)
class CastingIT extends AbstractPostgresIT {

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

    /** Runs {@code sql} and drains every row so any per-row cast error is surfaced. */
    private static void consume(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            while (rs.next()) {
                // drain to force row production
            }
        }
    }

    /** Reads column 1 of the single row produced by {@code sql} as a String. */
    private static String str(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    /** Reads column 1 of the single row produced by {@code sql} as an int. */
    private static Integer intval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    /** Reads column 1 of the single row produced by {@code sql} as a double. */
    private static Double dval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getDouble(1);
        }
    }

    /** Reads column 1 of the single row produced by {@code sql} as a boolean. */
    private static Boolean boolval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getBoolean(1);
        }
    }

    /** Reads column 1 of the single row produced by {@code sql} as the given type. */
    private static <T> T as(String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    @Test
    void textToInt() {
        assertEquals(123, intval("SELECT '123'::int4"));
        assertEquals(42, intval("SELECT '  42  '::int4"));
    }

    @Test
    void intToText() {
        assertEquals("123", str("SELECT 123::text"));
        assertEquals("123", str("SELECT 123::int4::text"));
    }

    @Test
    void numericRounding() {
        // Casting numeric to int4 rounds to nearest, it does not truncate.
        assertEquals(4, intval("SELECT 3.7::int4"));
        assertEquals(3, intval("SELECT 3.2::int4"));
    }

    @Test
    void boolCasts() {
        assertEquals(Boolean.TRUE, boolval("SELECT 'yes'::bool"));
        assertEquals(Boolean.TRUE, boolval("SELECT 1::bool"));
        assertEquals(Boolean.FALSE, boolval("SELECT 0::bool"));
        assertEquals(1, intval("SELECT true::int4"));
        assertEquals(0, intval("SELECT false::int4"));
    }

    @Test
    void textToNumeric() {
        BigDecimal value = as("SELECT '3.14'::numeric", BigDecimal.class);
        assertEquals(0, value.compareTo(new BigDecimal("3.14")));
    }

    @Test
    void doubleToNumericAndBack() {
        BigDecimal value = as("SELECT 2.5::float8::numeric", BigDecimal.class);
        assertEquals(0, value.compareTo(new BigDecimal("2.5")));
    }

    @Test
    void invalidIntCastFails() {
        PgException ex = assertThrows(PgException.class, () -> consume("SELECT 'abc'::int4"));
        assertEquals("22P02", ex.sqlState());
    }

    @Test
    void invalidBoolCastFails() {
        assertThrows(PgException.class, () -> consume("SELECT 'maybe'::bool"));
    }

    @Test
    void overflowCastFails() {
        PgException ex = assertThrows(PgException.class, () -> consume("SELECT 99999999999::int4"));
        assertEquals("22003", ex.sqlState());
    }

    @Test
    void charToVarcharTrimsPadding() {
        // char(5) blank-pads to its declared width, but casting bpchar to varchar/text trims the
        // trailing blanks, so the padding is dropped (PostgreSQL semantics).
        assertEquals("ab   ", str("SELECT 'ab'::char(5)"));
        String value = str("SELECT 'ab'::char(5)::varchar");
        assertEquals("ab", value);
        assertEquals(2, value.length());
    }
}
