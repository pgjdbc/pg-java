package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import org.junit.jupiter.api.Test;

/**
 * {@code setObject(i, value, targetSqlType)} for the numeric target types. JDBC's conversion table
 * allows any numeric type, a boolean, and a numeric string as the source for any numeric target, so
 * the value has to be interpreted as a number rather than re-parsed from its text -- which is what
 * made a Float fail against SMALLINT and a Boolean fail against DECIMAL.
 */
class SetObjectNumericIT extends AbstractJdbcPostgresIT {

    private static Object roundTrip(Connection con, Object value, int targetSqlType, String columnType)
            throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("SELECT CAST(? AS " + columnType + ")")) {
            ps.setObject(1, value, targetSqlType);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getObject(1);
            }
        }
    }

    @Test
    void aFloatBindsToTheIntegerTypes() throws SQLException {
        try (Connection con = connect()) {
            assertEquals((short) 32767, roundTrip(con, 32767F, Types.SMALLINT, "int2"));
            assertEquals((short) -32768, roundTrip(con, -32768F, Types.SMALLINT, "int2"));
            assertEquals(7, roundTrip(con, 7.0d, Types.INTEGER, "int4"));
            assertEquals(9L, roundTrip(con, 9.0f, Types.BIGINT, "int8"));
        }
    }

    @Test
    void aBooleanBindsToTheNumericTypes() throws SQLException {
        try (Connection con = connect()) {
            assertEquals(
                    0, ((BigDecimal) roundTrip(con, Boolean.TRUE, Types.DECIMAL, "numeric")).compareTo(BigDecimal.ONE));
            assertEquals(
                    0,
                    ((BigDecimal) roundTrip(con, Boolean.FALSE, Types.NUMERIC, "numeric")).compareTo(BigDecimal.ZERO));
            assertEquals(1.0d, roundTrip(con, Boolean.TRUE, Types.DOUBLE, "float8"));
            assertEquals(0.0d, roundTrip(con, Boolean.FALSE, Types.DOUBLE, "float8"));
            assertEquals(1, roundTrip(con, Boolean.TRUE, Types.INTEGER, "int4"));
        }
    }

    @Test
    void aNumericStringStillBinds() throws SQLException {
        try (Connection con = connect()) {
            assertEquals(42, roundTrip(con, "42", Types.INTEGER, "int4"));
            assertEquals(
                    0,
                    ((BigDecimal) roundTrip(con, "1.25", Types.NUMERIC, "numeric")).compareTo(new BigDecimal("1.25")));
        }
    }

    /** A float that is not a whole number cannot become an integer without losing the fraction. */
    @Test
    void aFractionalValueIsRejectedForAnIntegerTarget() throws SQLException {
        try (Connection con = connect();
                PreparedStatement ps = con.prepareStatement("SELECT CAST(? AS int4)")) {
            assertThrows(SQLException.class, () -> ps.setObject(1, 1.5f, Types.INTEGER));
        }
    }

    /** A float keeps its shortest text form rather than its binary expansion. */
    @Test
    void aFloatKeepsItsPrintedValue() throws SQLException {
        try (Connection con = connect()) {
            assertEquals(
                    0, ((BigDecimal) roundTrip(con, 0.1f, Types.NUMERIC, "numeric")).compareTo(new BigDecimal("0.1")));
        }
    }
}
