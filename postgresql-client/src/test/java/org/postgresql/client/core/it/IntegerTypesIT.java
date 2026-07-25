package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * Round-trips the integer family (int2/int4/int8 and oid) through a real PostgreSQL: a Java
 * value is bound as a parameter, cast to the target type by the server, and decoded back,
 * checking the full-width boundaries and SQL NULL (ADR-0011, ADR-0003).
 */
@Timeout(60)
class IntegerTypesIT extends AbstractPostgresIT {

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
    void int2RoundTripsBoundaries() {
        assertEquals(Short.MIN_VALUE, roundTrip("int2", Short.MIN_VALUE, Short.class));
        assertEquals(Short.MAX_VALUE, roundTrip("int2", Short.MAX_VALUE, Short.class));
        assertEquals((short) 0, roundTrip("int2", (short) 0, Short.class));
    }

    @Test
    void int4RoundTripsBoundaries() {
        assertEquals(Integer.MIN_VALUE, roundTrip("int4", Integer.MIN_VALUE, Integer.class));
        assertEquals(Integer.MAX_VALUE, roundTrip("int4", Integer.MAX_VALUE, Integer.class));
        assertEquals(0, roundTrip("int4", 0, Integer.class));
        assertEquals(-1, roundTrip("int4", -1, Integer.class));
    }

    @Test
    void int8RoundTripsBoundaries() {
        assertEquals(Long.MIN_VALUE, roundTrip("int8", Long.MIN_VALUE, Long.class));
        assertEquals(Long.MAX_VALUE, roundTrip("int8", Long.MAX_VALUE, Long.class));
        assertEquals(0L, roundTrip("int8", 0L, Long.class));
    }

    @Test
    void oidDecodesAcrossTheUnsignedRange() {
        // oid is unsigned 32-bit; the int8 codec carries it, so the top of the range fits a Long.
        assertEquals(0L, selectAs("SELECT 0::oid", Long.class));
        assertEquals(4294967295L, selectAs("SELECT 4294967295::oid", Long.class));
    }

    @Test
    void integerLiteralsDecode() {
        assertEquals((short) 1234, selectAs("SELECT 1234::int2", Short.class));
        assertEquals(123456, selectAs("SELECT 123456::int4", Integer.class));
        assertEquals(123456789012L, selectAs("SELECT 123456789012::int8", Long.class));
    }

    @Test
    void typedGettersReadIntegers() {
        try (PgResultStream rs = connection.execute("SELECT 7::int2, 8::int4, 9::int8")) {
            assertTrue(rs.next());
            assertEquals(8, rs.currentRow().getInt(2));
            assertEquals(9L, rs.currentRow().getLong(3));
        }
    }

    @Test
    void nullIntegerIsNull() {
        assertNull(roundTrip("int4", null, Integer.class));
        try (PgResultStream rs = connection.execute("SELECT NULL::int8", List.of())) {
            assertTrue(rs.next());
            assertNull(rs.currentRow().getLong(1));
        }
    }
}
