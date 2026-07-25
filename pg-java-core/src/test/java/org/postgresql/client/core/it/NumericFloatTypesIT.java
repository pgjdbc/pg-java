package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Round-trips the numeric/decimal and floating-point families (numeric, float4, float8, money)
 * through a real PostgreSQL: a Java value is bound as a parameter, cast to the target type by
 * the server, and decoded back, exercising scale preservation, full-width boundaries, the IEEE
 * special values NaN/Infinity/-Infinity, and SQL NULL (ADR-0011, ADR-0003).
 *
 * <p>numeric maps to {@link java.math.BigDecimal}, float4 to {@link Float}, float8 to
 * {@link Double}, and money to {@link java.math.BigDecimal}. BigDecimal equality is
 * scale-sensitive, so value comparisons use {@code compareTo == 0} rather than {@code equals}.
 */
@Timeout(60)
class NumericFloatTypesIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
        // Pin lc_monetary so money output is the stable 'C' locale form (e.g. '$1234.56').
        connection.execute("SET lc_monetary TO 'C'").close();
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
    void numericRoundTrips() {
        // numeric without a declared scale preserves the value and its scale exactly.
        assertEquals(
                0,
                new BigDecimal("12345.6789")
                        .compareTo(roundTrip("numeric", new BigDecimal("12345.6789"), BigDecimal.class)));

        BigDecimal large = new BigDecimal("123456789012345678901234567890.123456789");
        assertEquals(0, large.compareTo(roundTrip("numeric", large, BigDecimal.class)));

        BigDecimal negative = new BigDecimal("-9876.54321");
        assertEquals(0, negative.compareTo(roundTrip("numeric", negative, BigDecimal.class)));

        assertEquals(0, BigDecimal.ZERO.compareTo(roundTrip("numeric", BigDecimal.ZERO, BigDecimal.class)));
    }

    @Test
    void numericWithScale() {
        assertEquals(0, new BigDecimal("1.00").compareTo(selectAs("SELECT 1.0::numeric(10,2)", BigDecimal.class)));
    }

    @Test
    void float4RoundTrips() {
        assertEquals(3.14f, roundTrip("float4", 3.14f, Float.class));
        assertEquals(Float.MIN_VALUE, roundTrip("float4", Float.MIN_VALUE, Float.class));
        assertEquals(Float.MAX_VALUE, roundTrip("float4", Float.MAX_VALUE, Float.class));
        assertEquals(-2.5f, roundTrip("float4", -2.5f, Float.class));
        assertEquals(0.0f, roundTrip("float4", 0.0f, Float.class));
    }

    @Test
    void float8RoundTrips() {
        assertEquals(3.141592653589793d, roundTrip("float8", 3.141592653589793d, Double.class));
        if (serverAtLeast(9, 2)) {
            // Double.MIN_VALUE is subnormal, which pre-9.2 float8in rejects as out of range.
            assertEquals(Double.MIN_VALUE, roundTrip("float8", Double.MIN_VALUE, Double.class));
        }
        assertEquals(Double.MAX_VALUE, roundTrip("float8", Double.MAX_VALUE, Double.class));
        assertEquals(-2.5d, roundTrip("float8", -2.5d, Double.class));
        assertEquals(0.0d, roundTrip("float8", 0.0d, Double.class));
    }

    @Test
    void floatSpecialValues() {
        // Decode via server literals: these are the canonical, locale-independent spellings.
        assertTrue(Double.isNaN(selectAs("SELECT 'NaN'::float8", Double.class)));
        assertEquals(Double.POSITIVE_INFINITY, selectAs("SELECT 'Infinity'::float8", Double.class));
        assertEquals(Double.NEGATIVE_INFINITY, selectAs("SELECT '-Infinity'::float8", Double.class));

        assertTrue(Float.isNaN(selectAs("SELECT 'NaN'::float4", Float.class)));
        assertEquals(Float.POSITIVE_INFINITY, selectAs("SELECT 'Infinity'::float4", Float.class));
        assertEquals(Float.NEGATIVE_INFINITY, selectAs("SELECT '-Infinity'::float4", Float.class));

        // Round-tripping the special values as bound parameters should also survive.
        assertTrue(Double.isNaN(roundTrip("float8", Double.NaN, Double.class)));
        assertEquals(Double.POSITIVE_INFINITY, roundTrip("float8", Double.POSITIVE_INFINITY, Double.class));
        assertEquals(Double.NEGATIVE_INFINITY, roundTrip("float8", Double.NEGATIVE_INFINITY, Double.class));
        assertTrue(Float.isNaN(roundTrip("float4", Float.NaN, Float.class)));
        assertEquals(Float.POSITIVE_INFINITY, roundTrip("float4", Float.POSITIVE_INFINITY, Float.class));
        assertEquals(Float.NEGATIVE_INFINITY, roundTrip("float4", Float.NEGATIVE_INFINITY, Float.class));
    }

    @Test
    void moneyDecodes() {
        // money and numeric both decode to BigDecimal, so get(.., BigDecimal.class) would resolve
        // to the numeric codec; getObject() uses the column's money OID and the MoneyCodec.
        try (PgResultStream rs = connection.execute("SELECT 1234.56::money")) {
            assertTrue(rs.next());
            BigDecimal money = (BigDecimal) rs.currentRow().getObject(1);
            assertNotNull(money, "expected money to decode");
            assertEquals(0, new BigDecimal("1234.56").compareTo(money));
        }
    }

    @Test
    void nullNumeric() {
        assertNull(roundTrip("numeric", null, BigDecimal.class));
        try (PgResultStream rs = connection.execute("SELECT NULL::float8", List.of())) {
            assertTrue(rs.next());
            assertNull(rs.currentRow().getDouble(1));
        }
    }
}
