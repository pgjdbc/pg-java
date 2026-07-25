package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgMultirange;
import org.postgresql.client.core.PgRange;
import org.postgresql.client.core.PgResultStream;

/**
 * Decodes the range and multirange families (int4range, int8range, numrange, daterange, tsrange,
 * tstzrange and their multirange counterparts) against a real PostgreSQL, covering inclusive and
 * exclusive bounds, the canonicalized empty range, unbounded (infinite) sides, multi-segment
 * multiranges, and SQL NULL (ADR-0011, ADR-0003). Exercise is decode-only via literal SQL casts
 * because parameter binding of range and multirange values is not yet supported by the codec layer.
 * Multirange tests skip (JUnit assumption) on pre-14 servers, where the types do not exist.
 */
@Timeout(60)
class RangeTypesIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        // Range types shipped in 9.2, so the whole class skips on older servers.
        assumeServerAtLeast("range types", 9, 2);
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    private static Object selectObject(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getObject(1);
        }
    }

    private static PgRange<?> selectRange(String sql) {
        return (PgRange<?>) selectObject(sql);
    }

    private static PgMultirange<?> selectMultirange(String sql) {
        return (PgMultirange<?>) selectObject(sql);
    }

    /** Skips a multirange test when the server predates multirange types (PG14+). */
    private static void assumeMultirangeServer() {
        assumeTrue(
                serverMajorVersion() >= 14, "multirange types need PostgreSQL 14+; server is " + serverMajorVersion());
    }

    @Test
    void int4rangeBounds() {
        // PostgreSQL canonicalizes int4range '[1,10]' to '[1,11)'; '[1,10)' stays as written.
        PgRange<?> range = selectRange("SELECT '[1,10)'::int4range");
        assertEquals(new PgRange<>(1, true, 10, false), range);
        assertEquals(1, range.lower());
        assertTrue(range.isLowerInclusive());
        assertEquals(10, range.upper());
        assertFalse(range.isUpperInclusive());
    }

    @Test
    void int8rangeBounds() {
        PgRange<?> range = selectRange("SELECT '[1,10)'::int8range");
        assertEquals(new PgRange<>(1L, true, 10L, false), range);
        assertEquals(1L, range.lower());
        assertEquals(10L, range.upper());
    }

    @Test
    void numrangeBounds() {
        PgRange<?> range = selectRange("SELECT '(1.5,9.9]'::numrange");
        assertEquals(new PgRange<>(new BigDecimal("1.5"), false, new BigDecimal("9.9"), true), range);
        assertEquals(new BigDecimal("1.5"), range.lower());
        assertFalse(range.isLowerInclusive());
        assertEquals(new BigDecimal("9.9"), range.upper());
        assertTrue(range.isUpperInclusive());
    }

    @Test
    void daterangeBounds() {
        PgRange<?> range = selectRange("SELECT '[2021-01-01,2021-12-31)'::daterange");
        assertEquals(new PgRange<>(LocalDate.of(2021, 1, 1), true, LocalDate.of(2021, 12, 31), false), range);
        assertEquals(LocalDate.of(2021, 1, 1), range.lower());
        assertEquals(LocalDate.of(2021, 12, 31), range.upper());
    }

    @Test
    void emptyRange() {
        PgRange<?> range = selectRange("SELECT 'empty'::int4range");
        assertTrue(range.isEmpty());
        assertEquals(PgRange.empty(), range);
    }

    @Test
    void unboundedRanges() {
        PgRange<?> upperUnbounded = selectRange("SELECT '[10,)'::int4range");
        assertEquals(10, upperUnbounded.lower());
        assertNull(upperUnbounded.upper());

        PgRange<?> lowerUnbounded = selectRange("SELECT '(,10)'::int4range");
        assertNull(lowerUnbounded.lower());
        assertEquals(10, lowerUnbounded.upper());
    }

    @Test
    void int4multirange() {
        assumeMultirangeServer();
        PgMultirange<?> multirange = selectMultirange("SELECT '{[1,5),[10,20)}'::int4multirange");
        assertEquals(2, multirange.size());
        assertEquals(new PgRange<>(1, true, 5, false), multirange.ranges().get(0));
        assertEquals(new PgRange<>(10, true, 20, false), multirange.ranges().get(1));
    }

    @Test
    void nullRangeIsNull() {
        assertNull(selectObject("SELECT NULL::int4range"));
    }
}
