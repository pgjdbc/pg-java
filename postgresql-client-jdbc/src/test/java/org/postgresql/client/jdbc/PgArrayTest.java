package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.Oids;

/**
 * Unit tests for the write-side of {@link PgArray} used by {@code Connection.createArrayOf} and
 * {@code PreparedStatement.setArray} (N3.1).
 */
class PgArrayTest {

    @Test
    void toListFlattensAndNestsObjectArrays() {
        assertEquals(List.of(1, 2, 3), PgArray.toList(new Object[] {1, 2, 3}, Oids.INT4));
        List<Object> nested = PgArray.toList(new Object[] {new Object[] {1, 2}, new Object[] {3, 4}}, Oids.INT4);
        assertEquals(List.of(List.of(1, 2), List.of(3, 4)), nested);
    }

    @Test
    void toListAcceptsPrimitiveAndMultiDimArrays() {
        assertEquals(List.of(true, false), PgArray.toList(new boolean[] {true, false}, Oids.BOOL));
        assertEquals(List.of(List.of(1, 2), List.of(3, 4)), PgArray.toList(new int[][] {{1, 2}, {3, 4}}, Oids.INT4));
    }

    @Test
    void toListKeepsByteaElementsWhole() {
        byte[] a = {1, 2};
        byte[] b = {3};
        List<Object> out = PgArray.toList(new byte[][] {a, b}, Oids.BYTEA);
        assertEquals(2, out.size());
        assertArrayEquals(a, (byte[]) out.get(0));
        assertArrayEquals(b, (byte[]) out.get(1));
    }

    @Test
    void elementsAreExposedForBinding() {
        PgArray array = new PgArray(List.of("a", "b"), Oids.TEXT);
        assertEquals(List.of("a", "b"), array.elements());
    }

    @Test
    void reportsBaseTypeFromElementOid() {
        PgArray array = new PgArray(List.of(1, 2), Oids.INT4);
        assertEquals("int4", array.getBaseTypeName());
        assertEquals(Types.INTEGER, array.getBaseType());
    }

    @Test
    void getArrayMaterializesNestedJavaArrays() {
        PgArray array = new PgArray(List.of(List.of(1, 2), List.of(3, 4)), Oids.INT4);
        Object[] outer = (Object[]) array.getArray();
        assertArrayEquals(new Object[] {1, 2}, (Object[]) outer[0]);
        assertArrayEquals(new Object[] {3, 4}, (Object[]) outer[1]);
    }
}
