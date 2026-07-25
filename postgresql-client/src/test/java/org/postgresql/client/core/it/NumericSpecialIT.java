package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Collections;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises NUMERIC edge cases beyond the basic round trips in {@link NumericFloatTypesIT}:
 * the non-finite 'NaN' value, very high precision, server-side scale rounding, signed zero,
 * extreme magnitudes via scientific notation, and insignificant leading/trailing zeros
 * (ADR-0011, ADR-0003).
 *
 * <p>numeric maps to {@link java.math.BigDecimal}. BigDecimal equality is scale-sensitive, so
 * value comparisons use {@code compareTo == 0} rather than {@code equals} unless a specific
 * scale is intended.
 */
@Timeout(60)
class NumericSpecialIT extends AbstractPostgresIT {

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

    /** Binds {@code value}, casts it to {@code pgType} on the server, and decodes it back as {@code type}. */
    private static <T> T roundTrip(String pgType, Object value, Class<T> type) {
        try (PgResultStream rs = connection.execute("SELECT $1::" + pgType, Collections.singletonList(value))) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    /** Decodes the single value produced by {@code sql} as {@code type}. */
    private static <T> T selectAs(String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    @Test
    void nanNumericDecodes() {
        // PostgreSQL numeric supports 'NaN', but BigDecimal has no non-finite representation.
        // ScalarCodecs.NumericCodec.decodeText explicitly rejects "NaN" (and Infinity/-Infinity)
        // by throwing a PgException ("numeric value NaN has no BigDecimal representation"), so
        // decoding 'NaN'::numeric as a BigDecimal must throw rather than return a sentinel.
        assertThrows(PgException.class, () -> selectAs("SELECT 'NaN'::numeric", BigDecimal.class));
    }

    @Test
    void highPrecisionNumeric() {
        BigDecimal value = new BigDecimal("12345678901234567890.12345678901234567890");
        assertEquals(0, value.compareTo(roundTrip("numeric", value, BigDecimal.class)));
    }

    @Test
    void numericScaleRounding() {
        // numeric(5,2) truncates the value to scale 2; 1.2345 rounds down to 1.23.
        assertEquals(0, new BigDecimal("1.23").compareTo(selectAs("SELECT 1.2345::numeric(5,2)", BigDecimal.class)));
        // 1.999 rounds up to 2.00 (unambiguous regardless of rounding mode).
        assertEquals(0, new BigDecimal("2.00").compareTo(selectAs("SELECT 1.999::numeric(5,2)", BigDecimal.class)));
    }

    @Test
    void negativeAndZeroNumeric() {
        assertEquals(
                0,
                new BigDecimal("-0.0001").compareTo(roundTrip("numeric", new BigDecimal("-0.0001"), BigDecimal.class)));
        assertEquals(0, BigDecimal.ZERO.compareTo(roundTrip("numeric", BigDecimal.ZERO, BigDecimal.class)));
    }

    @Test
    void veryLargeAndVerySmall() {
        assertEquals(0, new BigDecimal("10000000000").compareTo(selectAs("SELECT 1e10::numeric", BigDecimal.class)));
        assertEquals(0, new BigDecimal("0.0000000001").compareTo(selectAs("SELECT 1e-10::numeric", BigDecimal.class)));
    }

    @Test
    void numericWithLeadingTrailingZeros() {
        assertEquals(0, new BigDecimal("100.5").compareTo(selectAs("SELECT 00100.500::numeric", BigDecimal.class)));
    }
}
