package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** Reads scalars, metadata, and NULLs over the JDBC ResultSet, and verifies binary decode (N3.2/N3.6). */
class ResultSetQueryIT extends AbstractJdbcPostgresIT {

    @Test
    void readsScalarsMetadataAndNulls() throws Exception {
        try (Connection conn = connect();
                Statement st = conn.createStatement();
                ResultSet rs =
                        st.executeQuery("select 42::int4 as n, 'hi'::text as s, 3.5::float8 as d, null::int4 as e")) {
            ResultSetMetaData md = rs.getMetaData();
            assertEquals(4, md.getColumnCount());
            assertEquals("n", md.getColumnLabel(1));

            assertTrue(rs.next());
            assertEquals(42, rs.getInt("n"));
            assertEquals("hi", rs.getString("s"));
            assertEquals(3.5, rs.getDouble("d"), 1e-9);
            assertEquals(0, rs.getInt("e"));
            assertTrue(rs.wasNull());
            assertNull(rs.getObject("e"));
        }
    }

    /**
     * With prepareThreshold=1 the second execution is server-prepared, so the driver requests binary
     * for the stable scalars. Asserting edge values here is the real-server wire-compat check that
     * N3.2 deferred to N3.6 (big-endian int/long/double, bool, raw bytea).
     */
    @Test
    void binaryResultFormatMatchesTheServerForPreparedStatements() throws Exception {
        Properties props = new Properties();
        props.setProperty("user", pgUser());
        props.setProperty("password", pgPassword());
        props.setProperty("sslmode", "disable");
        props.setProperty("allowUnencryptedPasswordAuth", "true");
        props.setProperty("prepareThreshold", "1");
        try (Connection conn = DriverManager.getConnection(jdbcUrl(), props);
                PreparedStatement ps = conn.prepareStatement("select (-2147483648)::int4 as imin, "
                        + "9223372036854775807::int8 as lmax, 3.25::float8 as d, true::bool as b, "
                        + "'\\xdeadbeef'::bytea as raw")) {
            // Execute twice: the second runs through the server-prepared (binary) path.
            for (int i = 0; i < 2; i++) {
                assertRow(ps);
            }
        }
    }

    /**
     * setObject(idx, value, targetSqlType) must honor the target type for non-null values, so a String
     * bound as INTEGER/BOOLEAN reaches the server with the right type rather than as a varchar that
     * would break type-checked expressions (analysis-004 F18).
     */
    @Test
    void setObjectHonorsTargetSqlTypeForNonNull() throws Exception {
        try (Connection conn = connect()) {
            try (PreparedStatement ps = conn.prepareStatement("select ? + 1")) {
                ps.setObject(1, "42", Types.INTEGER); // a String coerced to int4 by the target type
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(43, rs.getInt(1));
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("select not ?")) {
                ps.setObject(1, "true", Types.BOOLEAN); // a String coerced to bool
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(false, rs.getBoolean(1));
                }
            }
        }
    }

    private static void assertRow(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertEquals(Integer.MIN_VALUE, rs.getInt("imin"));
            assertEquals(Long.MAX_VALUE, rs.getLong("lmax"));
            assertEquals(3.25, rs.getDouble("d"), 0.0);
            assertTrue(rs.getBoolean("b"));
            assertArrayEquals(new byte[] {(byte) 0xde, (byte) 0xad, (byte) 0xbe, (byte) 0xef}, rs.getBytes("raw"));
        }
    }
}
