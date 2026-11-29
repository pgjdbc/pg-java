package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pins pgjdbc's hstore contract through the compat surface (mirrors pgjdbc's HStoreTest): untyped
 * {@code getObject} on an hstore column returns {@code Map}, result-set metadata reports
 * {@code java.util.Map} (even when read before the first row, on a fresh connection),
 * {@code getString} returns the server's text form, and {@code setObject} with a {@code Map} binds
 * a parameter typed with the database's resolved hstore OID (so {@code ?::text} renders the hstore
 * literal, not the Map's toString).
 */
class HstoreCompatIT extends AbstractCompatPostgresIT {

    private static boolean hstoreAvailable(Connection con) {
        try (Statement stmt = con.createStatement()) {
            stmt.execute("CREATE EXTENSION IF NOT EXISTS hstore");
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    @Test
    void selectReadsAsMapWithMapMetadata() throws SQLException {
        try (Connection con = connect()) {
            assumeTrue(hstoreAvailable(con), "server can install hstore");
            try (PreparedStatement ps = con.prepareStatement("SELECT 'a=>1,b=>2'::hstore");
                    ResultSet rs = ps.executeQuery()) {
                // Metadata is read before the first row, on a connection that has never seen an
                // hstore: this is what forces the lazy pg_type resolution.
                assertEquals(Map.class.getName(), rs.getMetaData().getColumnClassName(1));
                assertEquals("hstore", rs.getMetaData().getColumnTypeName(1));
                assertTrue(rs.next());
                Map<String, Object> expected = new HashMap<>();
                expected.put("a", "1");
                expected.put("b", "2");
                assertEquals(expected, rs.getObject(1));
                String text = rs.getString(1);
                assertTrue(
                        "\"a\"=>\"1\", \"b\"=>\"2\"".equals(text) || "\"b\"=>\"2\", \"a\"=>\"1\"".equals(text),
                        "unexpected hstore text: " + text);
            }
        }
    }

    @Test
    void selectReadsNullValue() throws SQLException {
        try (Connection con = connect()) {
            assumeTrue(hstoreAvailable(con), "server can install hstore");
            try (PreparedStatement ps = con.prepareStatement("SELECT 'a=>NULL'::hstore");
                    ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(Collections.singletonMap("a", null), rs.getObject(1));
                assertEquals("\"a\"=>NULL", rs.getString(1));
            }
        }
    }

    @Test
    void mapParameterBindsAsTypedHstore() throws SQLException {
        try (Connection con = connect()) {
            assumeTrue(hstoreAvailable(con), "server can install hstore");
            // ?::text only renders the hstore form if the parameter is really typed hstore; an
            // untyped or varchar bind would pass the Map's toString through unchanged.
            try (PreparedStatement ps = con.prepareStatement("SELECT ?::text")) {
                ps.setObject(1, Collections.singletonMap("a", 1));
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("\"a\"=>\"1\"", rs.getString(1));
                }
            }
        }
    }

    @Test
    void mapParameterUsesTheExtensionTypeNotAnotherTypeNamedHstore() throws SQLException {
        try (Connection setup = connect()) {
            assumeTrue(hstoreAvailable(setup), "server can install hstore");
            try (Statement stmt = setup.createStatement()) {
                stmt.execute("DROP SCHEMA IF EXISTS hs_shadow CASCADE");
                stmt.execute("CREATE SCHEMA hs_shadow");
                stmt.execute("CREATE DOMAIN hs_shadow.hstore AS text CHECK (false)");
            }
            try (Connection con = connect();
                    PreparedStatement ps = con.prepareStatement("SELECT pg_typeof(?)::oid::int8, ("
                            + "SELECT t.oid::int8 FROM pg_type t JOIN pg_extension e ON e.oid = ("
                            + "SELECT refobjid FROM pg_depend WHERE objid = t.oid AND deptype = 'e')"
                            + " WHERE e.extname = 'hstore' AND t.typname = 'hstore')")) {
                ps.setObject(1, Collections.singletonMap("a", 1));
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals(rs.getLong(2), rs.getLong(1));
                }
            } finally {
                try (Statement stmt = setup.createStatement()) {
                    stmt.execute("DROP SCHEMA hs_shadow CASCADE");
                }
            }
        }
    }

    @Test
    void mapParameterRoundTripsBareSelectWithEscapes() throws SQLException {
        try (Connection con = connect()) {
            assumeTrue(hstoreAvailable(con), "server can install hstore");
            Map<String, String> map = Collections.singletonMap("a", "t'e\ns\"t");
            try (PreparedStatement ps = con.prepareStatement("SELECT ?")) {
                ps.setObject(1, map);
                try (ResultSet rs = ps.executeQuery()) {
                    assertEquals(Map.class.getName(), rs.getMetaData().getColumnClassName(1));
                    assertTrue(rs.next());
                    assertEquals(map, rs.getObject(1));
                    assertEquals("\"a\"=>\"t'e\ns\\\"t\"", rs.getString(1));
                }
            }
        }
    }

    @Test
    void mapColumnRoundTripsThroughATable() throws SQLException {
        try (Connection con = connect()) {
            assumeTrue(hstoreAvailable(con), "server can install hstore");
            try (Statement stmt = con.createStatement()) {
                stmt.execute("CREATE TEMP TABLE hstore_compat_it (id int, data hstore)");
            }
            Map<String, Object> map = new HashMap<>();
            map.put("k", "v");
            map.put("n", null);
            try (PreparedStatement ps = con.prepareStatement("INSERT INTO hstore_compat_it VALUES (?, ?)")) {
                ps.setInt(1, 1);
                ps.setObject(2, map);
                assertEquals(1, ps.executeUpdate());
            }
            try (PreparedStatement ps = con.prepareStatement("SELECT data FROM hstore_compat_it WHERE id = 1");
                    ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(map, rs.getObject(1));
            }
        }
    }
}
