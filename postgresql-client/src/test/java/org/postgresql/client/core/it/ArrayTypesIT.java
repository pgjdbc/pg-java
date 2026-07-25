package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Decodes the array families (int4[], int8[], text[], bool[], numeric[], date[], ...) against a
 * real PostgreSQL, covering quoting/escaping, empty arrays, NULL elements, multi-dimensional
 * nesting, and SQL NULL (ADR-0011, ADR-0003).
 *
 * <p>Arrays decode to {@link java.util.List} of {@code Object}; a multi-dimensional array becomes
 * nested lists. These tests are decode-only via literal SQL: arrays are not parameter-bound, the
 * server's array text format is parsed into the nested {@code List} shape and read back with
 * {@code getObject(1)}.
 */
@Timeout(60)
class ArrayTypesIT extends AbstractPostgresIT {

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

    private static List<?> selectArray(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return (List<?>) rs.currentRow().getObject(1);
        }
    }

    @Test
    void intArrayDecodes() {
        assertEquals(List.of(1, 2, 3), selectArray("SELECT '{1,2,3}'::int4[]"));
    }

    @Test
    void textArrayDecodes() {
        assertEquals(List.of("a", "b", "c"), selectArray("SELECT '{a,b,c}'::text[]"));
    }

    @Test
    void textArrayWithQuotedElements() {
        assertEquals(
                List.of("a,b", "c d", "he said 'hi'"),
                selectArray("SELECT ARRAY['a,b','c d','he said ''hi''']::text[]"));
    }

    @Test
    void boolArrayDecodes() {
        assertEquals(List.of(true, false, true), selectArray("SELECT '{t,f,t}'::bool[]"));
    }

    @Test
    void numericArrayDecodes() {
        assertEquals(
                List.of(new BigDecimal("1.1"), new BigDecimal("2.2")), selectArray("SELECT '{1.1,2.2}'::numeric[]"));
    }

    @Test
    void emptyArrayDecodes() {
        assertTrue(selectArray("SELECT '{}'::int4[]").isEmpty());
    }

    @Test
    void arrayWithNullElement() {
        List<?> arr = selectArray("SELECT '{1,NULL,3}'::int4[]");
        assertEquals(3, arr.size());
        assertNull(arr.get(1));
    }

    @Test
    void multiDimensionalArray() {
        assertEquals(List.of(List.of(1, 2), List.of(3, 4)), selectArray("SELECT '{{1,2},{3,4}}'::int4[]"));
    }

    @Test
    void nullArray() {
        try (PgResultStream rs = connection.execute("SELECT NULL::int4[]")) {
            assertTrue(rs.next(), "expected one row");
            assertNull(rs.currentRow().getObject(1));
        }
    }
}
