package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Array;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import org.junit.jupiter.api.Test;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.Oid;
import org.postgresql.jdbc.PgArray;

/**
 * The compat {@link PgArray} constructed straight from an array literal (mirrors what pgjdbc's
 * {@code jdbc2/ArrayTest} does with the same constructor). The literal goes through the same codec
 * that decodes the wire form, so the quoting and whitespace rules are the server's, not a second
 * parser's.
 */
class ArrayLiteralCompatIT extends AbstractCompatPostgresIT {

    private static PgArray array(Connection con, int oid, String literal) throws SQLException {
        return new PgArray(con.unwrap(BaseConnection.class), oid, literal);
    }

    @Test
    void decodesAQuotedTextArray() throws SQLException {
        try (Connection con = connect()) {
            Array arr = array(con, Oid.VARCHAR_ARRAY, "{f'a,\"fa\\\"b\",def,someString}");
            assertArrayEquals(new String[] {"f'a", "fa\"b", "def", "someString"}, (String[]) arr.getArray());
        }
    }

    @Test
    void decodesNullElements() throws SQLException {
        try (Connection con = connect()) {
            Array arr = array(con, Oid.INT4_ARRAY, "{1,NULL,3}");
            assertArrayEquals(new Integer[] {1, null, 3}, (Integer[]) arr.getArray());
        }
    }

    @Test
    void decodesNestedArrays() throws SQLException {
        try (Connection con = connect()) {
            Array arr = array(con, Oid.INT4_ARRAY, "{{1,2},{3,4}}");
            Object[] rows = (Object[]) arr.getArray();
            assertEquals(2, rows.length);
            assertArrayEquals(new Integer[] {1, 2}, (Integer[]) rows[0]);
            assertArrayEquals(new Integer[] {3, 4}, (Integer[]) rows[1]);
        }
    }

    /** The base type comes from the OID, so it answers without decoding anything. */
    @Test
    void baseTypeComesFromTheOid() throws SQLException {
        try (Connection con = connect()) {
            Array arr = array(con, Oid.VARCHAR_ARRAY, null);
            assertEquals(Types.VARCHAR, arr.getBaseType());
            assertEquals("varchar", arr.getBaseTypeName());
        }
    }

    /** A null field string is a SQL NULL array: it reads as null and prints as null, never throws. */
    @Test
    void nullLiteralIsASqlNullArray() throws SQLException {
        try (Connection con = connect()) {
            Array arr = array(con, Oid.VARCHAR_ARRAY, null);
            assertNull(arr.toString());
            assertNull(arr.getArray());
        }
    }

    @Test
    void toStringReturnsTheLiteralUnchanged() throws SQLException {
        try (Connection con = connect()) {
            String literal = "{a,b,c}";
            assertEquals(literal, array(con, Oid.VARCHAR_ARRAY, literal).toString());
        }
    }
}
