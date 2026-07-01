package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.jackdb.pgjava.protocol.Oids;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the write-side of {@link PgArray} used by {@code Connection.createArrayOf} and
 * {@code PreparedStatement.setArray} (N3.1).
 */
class PgArrayTest {

    @Test
    void toListFlattensAndNestsObjectArrays() {
        assertEquals(List.of(1, 2, 3), PgArray.toList(new Object[] {1, 2, 3}));
        List<Object> nested = PgArray.toList(new Object[] {new Object[] {1, 2}, new Object[] {3, 4}});
        assertEquals(List.of(List.of(1, 2), List.of(3, 4)), nested);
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
