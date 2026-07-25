package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises the json/jsonb operators and functions against a real PostgreSQL (ADR-0011,
 * ADR-0003). Where {@link MiscTypesIT} confirms that json/jsonb values decode to their raw
 * server text, this suite drives the navigation and predicate operators ({@code ->},
 * {@code ->>}, {@code @>}, {@code ?}), the array/object builder and mutation functions
 * ({@code jsonb_build_object}, {@code jsonb_set}), and the set-returning and path-query
 * functions ({@code jsonb_array_elements_text}, {@code jsonb_path_query_first}). Each result
 * is decoded with the getter matching what the operator yields: {@code ->>} and text
 * functions as String, containment/existence as Boolean, and {@code jsonb_array_length} as
 * Integer.
 */
@Timeout(60)
class JsonOperationsIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        // Every test here works on jsonb, so the whole class skips on pre-9.4 servers.
        assumeServerAtLeast("jsonb", 9, 4);
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** Returns the single value produced by {@code sql} as text. */
    private static String selectString(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    /** Returns the single value produced by {@code sql} as a boolean. */
    private static Boolean selectBoolean(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getBoolean(1);
        }
    }

    /** Returns the single value produced by {@code sql} as an integer. */
    private static Integer selectInt(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    @Test
    void arrowOperators() {
        // -> navigates to a json object, ->> extracts the leaf as text.
        assertEquals("42", selectString("SELECT ('{\"a\": {\"b\": 42}}'::jsonb -> 'a' ->> 'b')"));
    }

    @Test
    void jsonbContainment() {
        assertEquals(Boolean.TRUE, selectBoolean("SELECT '{\"a\":1,\"b\":2}'::jsonb @> '{\"a\":1}'::jsonb"));
        assertEquals(Boolean.FALSE, selectBoolean("SELECT '{\"a\":1,\"b\":2}'::jsonb @> '{\"a\":9}'::jsonb"));
    }

    @Test
    void jsonbArrayLength() {
        assertEquals(Integer.valueOf(3), selectInt("SELECT jsonb_array_length('[10,20,30]'::jsonb)"));
    }

    @Test
    void jsonbBuildObject() {
        assumeServerAtLeast("jsonb_build_object", 9, 5);
        // jsonb canonical text uses a space after the colon; be tolerant with contains().
        String result = selectString("SELECT jsonb_build_object('x', 1, 'y', 'two')::text");
        assertTrue(result.contains("\"x\": 1"), "expected 'x' member, got: " + result);
        assertTrue(result.contains("\"y\": \"two\""), "expected 'y' member, got: " + result);
    }

    @Test
    void jsonbSet() {
        assumeServerAtLeast("jsonb_set", 9, 5);
        String result = selectString("SELECT jsonb_set('{\"a\":1}'::jsonb, '{a}', '99')::text");
        assertTrue(result.contains("99"), "expected updated value, got: " + result);
    }

    @Test
    void jsonArrayElementsText() {
        // Expands the array to one text row per element, then re-aggregates in order.
        String sql = "SELECT string_agg(value, ',' ORDER BY value) "
                + "FROM jsonb_array_elements_text('[\"a\",\"b\",\"c\"]'::jsonb) AS t(value)";
        assertEquals("a,b,c", selectString(sql));
    }

    @Test
    void jsonbExistsOperator() {
        // The ? operator tests top-level key existence.
        assertEquals(Boolean.TRUE, selectBoolean("SELECT '{\"k\":1}'::jsonb ? 'k'"));
        assertFalse(selectBoolean("SELECT '{\"k\":1}'::jsonb ? 'missing'"));
    }

    @Test
    void jsonPathQuery() {
        assumeServerAtLeast("SQL/JSON path queries", 12);
        assertEquals("2", selectString("SELECT jsonb_path_query_first('{\"a\":[1,2,3]}'::jsonb, '$.a[1]')::text"));
    }
}
