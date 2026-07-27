package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code Statement.setMaxFieldSize} caps how much of a wide value is returned. JDBC limits that to
 * the character and binary types: an integer read as a String is not a value the caller is guarding
 * against, and truncating it turns 12345 into 12 -- a different number, not a shorter one.
 */
class MaxFieldSizeIT extends AbstractJdbcPostgresIT {

    @Test
    void appliesToCharacterAndBinaryColumnsOnly() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            stmt.setMaxFieldSize(2);
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT 12345::int4, 'abcdef'::text, 'abcdef'::varchar(10), 'abcdef'::bytea, 1.5::float8")) {
                assertTrue(rs.next());

                assertEquals("12345", rs.getString(1), "an int is not a wide value to cap");
                assertTrue(rs.getBytes(1).length >= 4, "nor are its bytes");
                assertEquals("1.5", rs.getString(5));

                assertEquals("ab", rs.getString(2));
                assertEquals("ab", rs.getString(3));
                assertEquals("ab", new String(rs.getBytes(4), StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    void zeroMeansNoLimit() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            stmt.setMaxFieldSize(0);
            try (ResultSet rs = stmt.executeQuery("SELECT 'abcdef'::text")) {
                assertTrue(rs.next());
                assertEquals("abcdef", rs.getString(1));
            }
        }
    }
}
