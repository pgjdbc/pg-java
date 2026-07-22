package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.jdbc.PgConnection;

/**
 * Exercises {@code createArrayOf} and array parameter binding across the shapes pgjdbc's ArrayTest
 * covers: object arrays, primitive arrays (reached through the widened
 * {@link PgConnection#createArrayOf(String, Object)}), multi-dimensional arrays, and bytea (whose
 * {@code byte[]} element is a scalar, not a dimension).
 */
class ArrayBindingIT extends AbstractCompatPostgresIT {

    @Test
    void objectArrayRoundTrips() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT ?::int4[]")) {
            ps.setArray(1, con.createArrayOf("int4", new Integer[] {0, -1, 2}));
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertArrayEquals(
                        new Integer[] {0, -1, 2}, (Integer[]) rs.getArray(1).getArray());
            }
        }
    }

    @Test
    void primitiveArrayViaUnwrap() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT ?::bool[]")) {
            Array array = con.unwrap(PgConnection.class).createArrayOf("boolean", new boolean[] {true, true, false});
            ps.setArray(1, array);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertArrayEquals(new Boolean[] {true, true, false}, (Boolean[])
                        rs.getArray(1).getArray());
            }
        }
    }

    @Test
    void multiDimPrimitiveArray() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT ?::int4[]")) {
            ps.setArray(1, con.unwrap(PgConnection.class).createArrayOf("int4", new int[][] {{1, 2}, {3, 4}}));
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                Object[] out = (Object[]) rs.getArray(1).getArray();
                assertEquals(2, out.length);
                assertArrayEquals(new Integer[] {1, 2}, (Integer[]) out[0]);
                assertArrayEquals(new Integer[] {3, 4}, (Integer[]) out[1]);
            }
        }
    }

    @Test
    void byteaElementStaysScalar() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT ?::bytea[]")) {
            byte[][] in = {{1, 2, 3}, {4, 5}};
            ps.setArray(1, con.createArrayOf("bytea", in));
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                Object[] out = (Object[]) rs.getArray(1).getArray();
                assertEquals(2, out.length);
                assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) out[0]);
                assertArrayEquals(new byte[] {4, 5}, (byte[]) out[1]);
            }
        }
    }

    @Test
    void nullElementsMakeASqlNullArray() throws SQLException {
        // pgjdbc semantics (ArrayTest.createNullArray): a null elements array is a SQL NULL of the
        // declared array type, not a rejection.
        try (Connection con = connect()) {
            Array array = con.createArrayOf("int4", null);
            assertNull(array.getArray());
            try (PreparedStatement ps = con.prepareStatement("SELECT ?::int4[]")) {
                ps.setArray(1, array);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertNull(rs.getArray(1));
                }
            }
        }
    }
}
