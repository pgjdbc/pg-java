package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Struct;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Binds a composite (row-type) value as a query parameter through {@link Connection#createStruct}
 * and {@link PreparedStatement#setObject} (C10.9, the write side of the composite codec). The OID
 * route resolves the row type by name via the connection's type cache at encode time, declares that
 * OID in Parse, and serializes the record text form {@code (f0,f1,...)}; the name lookup uses
 * {@code to_regtype}, so these tests require PostgreSQL 9.4+.
 */
@Timeout(60)
class CompositeParameterIT extends AbstractJdbcPostgresIT {

    @Test
    void compositeStructRoundTrips() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_addr");
            ddl.execute("DROP TYPE IF EXISTS addr_t");
            ddl.execute("CREATE TYPE addr_t AS (street text, zip int)");
            ddl.execute("CREATE TABLE t_addr (a addr_t)");

            Struct value = conn.createStruct("addr_t", new Object[] {"12 Main St", 90210});
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_addr (a) VALUES (?)")) {
                ps.setObject(1, value);
                assertEquals(1, ps.executeUpdate());
            }

            try (PreparedStatement ps = conn.prepareStatement("SELECT (a).street, (a).zip FROM t_addr");
                    ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "expected one row");
                assertEquals("12 Main St", rs.getString(1));
                assertEquals(90210, rs.getInt(2));
            }
        }
    }

    @Test
    void compositeFieldsNeedingQuotingRoundTrip() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS pair_t");
            ddl.execute("CREATE TYPE pair_t AS (a text, b text)");

            // A comma, a quote, a backslash, whitespace, and an empty string all round-trip through
            // the composite quoting/escaping (the inverse of the field parser).
            String tricky = "x,y \"z\" \\w";
            Struct value = conn.createStruct("pair_t", new Object[] {tricky, ""});
            try (PreparedStatement ps = conn.prepareStatement("SELECT (r).a, (r).b FROM (SELECT ?::pair_t AS r) s")) {
                ps.setObject(1, value);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "expected one row");
                    assertEquals(tricky, rs.getString(1));
                    assertEquals("", rs.getString(2));
                }
            }
        }
    }

    @Test
    void compositeNullFieldRoundTrips() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS opt_t");
            ddl.execute("CREATE TYPE opt_t AS (label text, n int)");

            Struct value = conn.createStruct("opt_t", new Object[] {null, 7});
            try (PreparedStatement ps =
                    conn.prepareStatement("SELECT (r).label, (r).n FROM (SELECT ?::opt_t AS r) s")) {
                ps.setObject(1, value);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next(), "expected one row");
                    assertEquals(null, rs.getString(1));
                    assertTrue(rs.wasNull(), "first field is SQL NULL");
                    assertEquals(7, rs.getInt(2));
                }
            }
        }
    }

    @Test
    void wrongAttributeCountFailsAtEncode() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS two_t");
            ddl.execute("CREATE TYPE two_t AS (a int, b int)");

            // One attribute for a two-field type: the composite codec rejects the mismatch at encode.
            Struct value = conn.createStruct("two_t", new Object[] {1});
            try (PreparedStatement ps = conn.prepareStatement("SELECT ?::two_t")) {
                ps.setObject(1, value);
                assertThrows(SQLException.class, ps::executeQuery);
            }
        }
    }

    @Test
    void batchOfCompositesRoundTrips() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_addr_b");
            ddl.execute("DROP TYPE IF EXISTS addr_b");
            ddl.execute("CREATE TYPE addr_b AS (street text, zip int)");
            ddl.execute("CREATE TABLE t_addr_b (a addr_b)");

            // Every set's composite type is resolved up front (while idle) before the pipelined batch
            // streams, so each row binds under the real row-type OID -- no mid-stream catalog query and
            // no silent literal fallback.
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_addr_b (a) VALUES (?)")) {
                ps.setObject(1, conn.createStruct("addr_b", new Object[] {"1 First St", 10001}));
                ps.addBatch();
                ps.setObject(1, conn.createStruct("addr_b", new Object[] {"2 Second St", 10002}));
                ps.addBatch();
                ps.setObject(1, conn.createStruct("addr_b", new Object[] {"3 Third St", 10003}));
                ps.addBatch();
                int[] counts = ps.executeBatch();
                assertArrayEquals(new int[] {1, 1, 1}, counts);
            }

            try (PreparedStatement ps =
                            conn.prepareStatement("SELECT (a).street, (a).zip FROM t_addr_b ORDER BY (a).zip");
                    ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("1 First St", rs.getString(1));
                assertEquals(10001, rs.getInt(2));
                assertTrue(rs.next());
                assertEquals("2 Second St", rs.getString(1));
                assertEquals(10002, rs.getInt(2));
                assertTrue(rs.next());
                assertEquals("3 Third St", rs.getString(1));
                assertEquals(10003, rs.getInt(2));
                assertTrue(!rs.next(), "exactly three rows");
            }
        }
    }

    @Test
    void arrayOfCompositesRoundTrips() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_pts");
            ddl.execute("DROP TYPE IF EXISTS pt_ca CASCADE");
            ddl.execute("CREATE TYPE pt_ca AS (x int, label text)");
            ddl.execute("CREATE TABLE t_pts (ps pt_ca[])");

            // The array type resolves from the element Structs' type name via pg_type.typarray, so
            // the value binds under the real pt_ca[] OID; a NULL element and a field needing
            // quoting ride along.
            Object[] elements = {
                conn.createStruct("pt_ca", new Object[] {1, "a,b \"c\""}),
                null,
                conn.createStruct("pt_ca", new Object[] {3, null}),
            };
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_pts (ps) VALUES (?)")) {
                ps.setArray(1, conn.createArrayOf("pt_ca", elements));
                assertEquals(1, ps.executeUpdate());
            }

            try (PreparedStatement ps = conn.prepareStatement("SELECT array_length(ps, 1), (ps[1]).x, (ps[1]).label,"
                            + " ps[2] IS NULL, (ps[3]).x, (ps[3]).label FROM t_pts");
                    ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(3, rs.getInt(1), "three elements");
                assertEquals(1, rs.getInt(2));
                assertEquals("a,b \"c\"", rs.getString(3));
                assertTrue(rs.getBoolean(4), "middle element is SQL NULL");
                assertEquals(3, rs.getInt(5));
                assertEquals(null, rs.getString(6));
            }
        }
    }

    @Test
    void batchOfCompositeArraysRoundTrips() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_pts_b");
            ddl.execute("DROP TYPE IF EXISTS pt_cab CASCADE");
            ddl.execute("CREATE TYPE pt_cab AS (x int, y int)");
            ddl.execute("CREATE TABLE t_pts_b (id int, ps pt_cab[])");

            // The batch pre-pass resolves the element type and its array type while idle, so every
            // pipelined row binds under the real pt_cab[] OID.
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_pts_b VALUES (?, ?)")) {
                for (int row = 1; row <= 3; row++) {
                    ps.setInt(1, row);
                    Object[] elements = {
                        conn.createStruct("pt_cab", new Object[] {row, 10 * row}),
                        conn.createStruct("pt_cab", new Object[] {-row, -10 * row}),
                    };
                    ps.setArray(2, conn.createArrayOf("pt_cab", elements));
                    ps.addBatch();
                }
                assertArrayEquals(new int[] {1, 1, 1}, ps.executeBatch());
            }

            try (PreparedStatement ps =
                            conn.prepareStatement("SELECT id, (ps[1]).x, (ps[2]).y FROM t_pts_b ORDER BY id");
                    ResultSet rs = ps.executeQuery()) {
                for (int row = 1; row <= 3; row++) {
                    assertTrue(rs.next(), "expected row " + row);
                    assertEquals(row, rs.getInt(1));
                    assertEquals(row, rs.getInt(2));
                    assertEquals(-10 * row, rs.getInt(3));
                }
                assertTrue(!rs.next(), "exactly three rows");
            }
        }
    }

    @Test
    void batchWithUnresolvableCompositeArrayFailsCleanlyAndLeavesConnectionUsable() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_junk_a");
            ddl.execute("CREATE TABLE t_junk_a (v text)");

            // An array whose element composite type does not resolve fails in the batch pre-pass,
            // before any Bind is streamed.
            Object[] elements = {conn.createStruct("no_such_composite_arr_zzz", new Object[] {"x"})};
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_junk_a (v) VALUES (?)")) {
                ps.setArray(1, conn.createArrayOf("no_such_composite_arr_zzz", elements));
                ps.addBatch();
                assertThrows(SQLException.class, ps::executeBatch);
            }

            // Nothing was sent, so the connection is still idle and usable.
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    @Test
    void batchWithUnresolvableCompositeFailsCleanlyAndLeavesConnectionUsable() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_junk");
            ddl.execute("CREATE TABLE t_junk (v text)");

            // A batch composite whose type name does not resolve fails before any Bind is streamed
            // (the pre-resolution pass), rather than being silently sent as a literal under OID 0.
            Struct value = conn.createStruct("no_such_composite_zzz", new Object[] {"x"});
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_junk (v) VALUES (?)")) {
                ps.setObject(1, value);
                ps.addBatch();
                assertThrows(SQLException.class, ps::executeBatch);
            }

            // Nothing was sent, so the connection is still idle and usable.
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }
}
