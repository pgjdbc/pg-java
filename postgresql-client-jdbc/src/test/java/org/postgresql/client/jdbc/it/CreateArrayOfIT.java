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

    /** A caller may name the type in SQL's spelling; the column it binds to is the same either way. */
    @Test
    void ansiTypeNamesBindToTheSameArrayType() throws Exception {
        try (Connection conn = connect()) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TEMP TABLE ansi_arrays ("
                        + "f double precision[], v character varying(8)[], t timestamp without time zone[])");
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO ansi_arrays VALUES (?, ?, ?)")) {
                ps.setArray(1, conn.createArrayOf("double precision", new Object[] {1d, 4d}));
                ps.setArray(2, conn.createArrayOf("character varying", new String[] {"abc", "de"}));
                ps.setArray(3, conn.createArrayOf("timestamp without time zone", new Object[] {
                    java.sql.Timestamp.valueOf("2004-04-09 09:01:00")
                }));
                assertEquals(1, ps.executeUpdate());
            }
            try (java.sql.Statement stmt = conn.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT f, v, t FROM ansi_arrays")) {
                assertTrue(rs.next());
                assertEquals(2, ((Object[]) rs.getArray(1).getArray()).length);
                assertEquals(2, ((Object[]) rs.getArray(2).getArray()).length);
                assertEquals(1, ((Object[]) rs.getArray(3).getArray()).length);
            }
        }
    }

    /**
     * The type name the caller gave is the authority. Passing literal Strings for a timestamp array
     * must bind as timestamp[], not text[] -- the server will not coerce the latter to the column.
     */
    @Test
    void literalElementsBindAsTheDeclaredTypeNotAsText() throws Exception {
        try (Connection conn = connect()) {
            try (java.sql.Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TEMP TABLE literal_arrays ("
                        + "ts timestamp without time zone[], n numeric[], i int4[])");
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO literal_arrays VALUES (?, ?, ?)")) {
                ps.setObject(1, conn.createArrayOf("timestamp without time zone", new Object[] {
                    "2023-09-05 16:21:50", "2012-01-01 13:02:03"
                }));
                ps.setObject(2, conn.createArrayOf("numeric", new Object[] {"1.50", "2.25"}));
                ps.setObject(3, conn.createArrayOf("int4", new Object[] {"7", null}));
                assertEquals(1, ps.executeUpdate());
            }
            try (java.sql.Statement stmt = conn.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT ts, n, i FROM literal_arrays")) {
                assertTrue(rs.next());
                Object[] timestamps = (Object[]) rs.getArray(1).getArray();
                assertEquals(2, timestamps.length);
                // A JDBC array's elements follow getObject's mapping, so a timestamp[] is Timestamp[].
                assertEquals(java.sql.Timestamp.valueOf("2023-09-05 16:21:50"), timestamps[0]);
                assertEquals(
                        new java.math.BigDecimal("1.50"),
                        ((Object[]) rs.getArray(2).getArray())[0]);
                assertEquals(7, ((Object[]) rs.getArray(3).getArray())[0]);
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
