package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import org.junit.jupiter.api.Test;

/**
 * {@link Array#getResultSet()}: one row per element, the 1-based index in column 1 and the value in
 * column 2, with the value column carrying the element's own type so reads convert as they would
 * from the original column.
 */
class ArrayResultSetIT extends AbstractJdbcPostgresIT {

    private static Array intArray(Connection con, Statement stmt, String literal) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("SELECT " + literal + "::int4[]")) {
            assertTrue(rs.next());
            return rs.getArray(1);
        }
    }

    @Test
    void yieldsIndexAndValuePairsInOrder() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{10,20,30}'");
            try (ResultSet rs = arr.getResultSet()) {
                assertEquals(2, rs.getMetaData().getColumnCount());
                assertEquals(Types.INTEGER, rs.getMetaData().getColumnType(2), "the element's own type");

                for (int i = 1; i <= 3; i++) {
                    assertTrue(rs.next());
                    assertEquals(i, rs.getLong(1));
                    assertEquals(i * 10, rs.getInt(2));
                }
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void nullElementsReadAsSqlNull() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{1,NULL,3}'");
            try (ResultSet rs = arr.getResultSet()) {
                assertTrue(rs.next());
                assertTrue(rs.next());
                assertNull(rs.getObject(2));
                assertTrue(rs.wasNull());
            }
        }
    }

    /** The window reports the indexes the caller asked about, not 1..count. */
    @Test
    void theWindowedFormKeepsTheOriginalIndexes() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{10,20,30,40}'");
            try (ResultSet rs = arr.getResultSet(2, 2)) {
                assertTrue(rs.next());
                assertEquals(2, rs.getLong(1));
                assertEquals(20, rs.getInt(2));
                assertTrue(rs.next());
                assertEquals(3, rs.getLong(1));
                assertEquals(30, rs.getInt(2));
                assertFalse(rs.next());
            }
        }
    }

    /** JDBC lets a caller ask for more elements than there are; the window simply ends. */
    @Test
    void askingBeyondTheEndYieldsWhatIsThere() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{10,20}'");
            try (ResultSet rs = arr.getResultSet(2, 100)) {
                assertTrue(rs.next());
                assertEquals(2, rs.getLong(1));
                assertFalse(rs.next());
            }
            try (ResultSet rs = arr.getResultSet(9, 5)) {
                assertFalse(rs.next());
            }
        }
    }

    /** The elements are in memory, so the result set walks backwards as well as forwards. */
    @Test
    void isScrollable() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{10,20,30}'");
            try (ResultSet rs = arr.getResultSet()) {
                while (rs.next()) {
                    // advance to the end
                }
                assertTrue(rs.previous());
                assertEquals(30, rs.getInt(2));
                assertTrue(rs.first());
                assertEquals(10, rs.getInt(2));
            }
        }
    }

    /** A JDBC array index is an int, including the one this result set reports. */
    @Test
    void theIndexColumnIsAnInteger() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{10}'");
            try (ResultSet rs = arr.getResultSet()) {
                assertEquals(Types.INTEGER, rs.getMetaData().getColumnType(1));
            }
        }
    }

    /** A multi-dimensional array is walked a level at a time: its values are themselves arrays. */
    @Test
    void nestedElementsReadAsArrays() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            Array arr = intArray(con, stmt, "'{{1,2},{3,4}}'");
            try (ResultSet rs = arr.getResultSet()) {
                assertEquals(Types.ARRAY, rs.getMetaData().getColumnType(2));
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
                try (ResultSet inner = rs.getArray(2).getResultSet()) {
                    assertEquals(Types.INTEGER, inner.getMetaData().getColumnType(2));
                    assertTrue(inner.next());
                    assertEquals(1, inner.getInt(2));
                    assertTrue(inner.next());
                    assertEquals(2, inner.getInt(2));
                    assertFalse(inner.next());
                }
            }
        }
    }

    /**
     * A JDBC array's elements follow the same type mapping getObject does, so a temporal array
     * materializes as java.sql.Date/Time/Timestamp -- ported code casts the result to those.
     */
    @Test
    void temporalArraysMaterializeAsTheJavaSqlTypes() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement();
                ResultSet rs = stmt.executeQuery("SELECT '{2004-04-09}'::date[], '{12:34:56}'::time[],"
                        + " '{2004-04-09 09:01:00}'::timestamp[]")) {
            assertTrue(rs.next());
            assertEquals(
                    java.sql.Date.valueOf("2004-04-09"),
                    ((java.sql.Date[]) rs.getArray(1).getArray())[0]);
            assertEquals(
                    java.sql.Time.valueOf("12:34:56"),
                    ((java.sql.Time[]) rs.getArray(2).getArray())[0]);
            assertEquals(
                    java.sql.Timestamp.valueOf("2004-04-09 09:01:00"),
                    ((java.sql.Timestamp[]) rs.getArray(3).getArray())[0]);
        }
    }

    @Test
    void textElementsKeepTheirType() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            try (ResultSet outer = stmt.executeQuery("SELECT '{a,b}'::text[]")) {
                assertTrue(outer.next());
                try (ResultSet rs = outer.getArray(1).getResultSet()) {
                    assertEquals(Types.VARCHAR, rs.getMetaData().getColumnType(2));
                    assertTrue(rs.next());
                    assertEquals("a", rs.getString(2));
                }
            }
        }
    }
}
