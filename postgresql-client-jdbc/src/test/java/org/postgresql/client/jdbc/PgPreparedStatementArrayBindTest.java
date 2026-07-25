package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Untyped {@code setObject} with a raw Java array binds a PG array, matching pgjdbc: the array is
 * normalized to the nested-{@link List} form the core array codec encodes (previously it fell
 * through to the default case and bound the array's {@code toString()}, which the server rejected
 * as a malformed array literal). A {@code byte[]} stays a bytea scalar, and a nested {@code byte[]}
 * element stays whole.
 */
class PgPreparedStatementArrayBindTest {

    @Test
    void objectArrayBindsAsList() throws SQLException {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertEquals(List.of(a, b), PgPreparedStatement.convert(new UUID[] {a, b}));
    }

    @Test
    void nestedObjectArrayBindsAsNestedLists() throws SQLException {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertEquals(List.of(List.of(a, b)), PgPreparedStatement.convert(new UUID[][] {{a, b}}));
    }

    @Test
    void primitiveArrayBindsAsList() throws SQLException {
        assertEquals(List.of(1, 2, 3), PgPreparedStatement.convert(new int[] {1, 2, 3}));
    }

    @Test
    void byteArrayStaysScalar() throws SQLException {
        byte[] bytea = new byte[] {1, 2, 3};
        assertSame(bytea, PgPreparedStatement.convert(bytea));
    }

    @Test
    void nestedByteArrayElementsStayWhole() throws SQLException {
        byte[] first = new byte[] {1, 2};
        byte[] second = new byte[] {3};
        assertEquals(List.of(first, second), PgPreparedStatement.convert(new byte[][] {first, second}));
    }

    @Test
    void elementsAreConvertedRecursively() throws SQLException {
        // JDBC value types inside the array go through the same per-element conversion as List
        // elements: java.sql.Date -> LocalDate.
        java.sql.Date date = java.sql.Date.valueOf("2026-07-22");
        assertEquals(
                List.of(java.time.LocalDate.of(2026, 7, 22)), PgPreparedStatement.convert(new java.sql.Date[] {date}));
    }
}
