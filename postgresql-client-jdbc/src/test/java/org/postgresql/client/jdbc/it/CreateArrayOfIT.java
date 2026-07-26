package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

/**
 * {@code createArrayOf} edge shapes pgjdbc supports (pgjdbc-suite ArrayTest): a null elements array
 * is a SQL NULL of the declared array type, and an all-null elements array declares its requested
 * type explicitly (nothing to infer from), so it round-trips as that array type rather than
 * degrading to an untyped literal.
 */
class CreateArrayOfIT extends AbstractJdbcPostgresIT {

    /**
     * setObject must bind a SQL NULL array the same way setArray does. It used to take a different
     * path through the value converter, which read the (absent) element list and threw NPE -- so
     * {@code setObject(i, conn.createArrayOf(type, null))} failed where {@code setArray} worked.
     */
    @Test
    void setObjectBindsANullArrayLikeSetArray() throws Exception {
        try (Connection conn = connect()) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT ?::float8[]")) {
                ps.setObject(1, conn.createArrayOf("float8", null));
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertNull(rs.getArray(1));
                    assertTrue(rs.wasNull());
                }
            }
        }
    }

    @Test
    void nullElementsMakeASqlNullArray() throws Exception {
        try (Connection conn = connect()) {
            Array arr = conn.createArrayOf("float8", null);
            assertNotNull(arr);
            assertNull(arr.getArray());
            try (PreparedStatement ps = conn.prepareStatement("SELECT ?::float8[]")) {
                ps.setArray(1, arr);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertNull(rs.getArray(1));
                }
            }
        }
    }

    @Test
    void allNullElementsRoundTripAsTheDeclaredType() throws Exception {
        try (Connection conn = connect()) {
            // String[] elements against an int8 declaration: nothing to infer from, so the declared
            // type must carry the bind (pgjdbc-suite ArrayTest.testCreateArrayOfNull).
            try (PreparedStatement ps = conn.prepareStatement("SELECT ?")) {
                ps.setArray(1, conn.createArrayOf("int8", new String[] {null, null}));
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    Long[] out = (Long[]) rs.getArray(1).getArray();
                    assertEquals(2, out.length);
                    assertNull(out[0]);
                    assertNull(out[1]);
                }
            }
        }
    }

    @Test
    void emptyArrayRoundTripsAsTheDeclaredType() throws Exception {
        try (Connection conn = connect()) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT ?")) {
                ps.setArray(1, conn.createArrayOf("int4", new Integer[0]));
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    Integer[] out = (Integer[]) rs.getArray(1).getArray();
                    assertEquals(0, out.length);
                }
            }
        }
    }
}
