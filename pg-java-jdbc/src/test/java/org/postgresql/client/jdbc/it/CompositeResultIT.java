package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Struct;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Reads composite (row-type) columns through the JDBC layer (C23.16, the read side of the composite
 * codec): {@code getObject} returns a {@link Struct} whose {@code getSQLTypeName} is the catalog
 * type name, nested composites become nested Structs, and a {@code composite[]} column's elements
 * convert inside {@code getObject}/{@code getArray}. The composite codec registers on first use, so
 * each test warms the type cache by draining the query once (the result-set close warm-up) before
 * asserting on a second execution.
 */
@Timeout(60)
class CompositeResultIT extends AbstractJdbcPostgresIT {

    /** Runs {@code sql} once and closes it, so idle warm-up resolves the user-defined column types. */
    private static void warmUp(Connection conn, String sql) throws Exception {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            rs.next();
        }
    }

    @Test
    void compositeColumnReturnsStruct() throws Exception {
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS addr_r");
            ddl.execute("CREATE TYPE addr_r AS (street text, zip int)");

            String sql = "SELECT ROW('12 Main St', 90210)::addr_r";
            warmUp(conn, sql);
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                assertTrue(rs.next(), "expected one row");
                Struct struct = assertInstanceOf(Struct.class, rs.getObject(1));
                assertEquals("addr_r", struct.getSQLTypeName());
                assertArrayEquals(new Object[] {"12 Main St", 90210}, struct.getAttributes());
            }
        }
    }

    @Test
    void nestedCompositeReturnsNestedStructs() throws Exception {
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS seg_r");
            ddl.execute("DROP TYPE IF EXISTS pt_r");
            ddl.execute("CREATE TYPE pt_r AS (x int, y int)");
            ddl.execute("CREATE TYPE seg_r AS (label text, p pt_r)");

            String sql = "SELECT ROW('s1', ROW(1,2)::pt_r)::seg_r";
            warmUp(conn, sql);
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                assertTrue(rs.next(), "expected one row");
                Struct outer = assertInstanceOf(Struct.class, rs.getObject(1));
                assertEquals("seg_r", outer.getSQLTypeName());
                Object[] attributes = outer.getAttributes();
                assertEquals("s1", attributes[0]);
                Struct inner = assertInstanceOf(Struct.class, attributes[1]);
                assertEquals("pt_r", inner.getSQLTypeName());
                assertArrayEquals(new Object[] {1, 2}, inner.getAttributes());
            }
        }
    }

    @Test
    void compositeArrayColumnConvertsElements() throws Exception {
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS pt2_r CASCADE");
            ddl.execute("CREATE TYPE pt2_r AS (x int, y int)");

            String sql = "SELECT ARRAY[ROW(1,2)::pt2_r, ROW(3,4)::pt2_r]";
            warmUp(conn, sql);
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                assertTrue(rs.next(), "expected one row");

                // getObject on a user-defined array yields its element List with Structs inside.
                List<?> elements = assertInstanceOf(List.class, rs.getObject(1));
                assertEquals(2, elements.size());
                Struct first = assertInstanceOf(Struct.class, elements.get(0));
                assertEquals("pt2_r", first.getSQLTypeName());
                assertArrayEquals(new Object[] {1, 2}, first.getAttributes());

                // getArray materializes the same elements as Structs.
                Array array = rs.getArray(1);
                Object[] materialized = (Object[]) array.getArray();
                assertEquals(2, materialized.length);
                Struct second = assertInstanceOf(Struct.class, materialized[1]);
                assertArrayEquals(new Object[] {3, 4}, second.getAttributes());
            }
        }
    }

    @Test
    void readStructRebindsAsParameter() throws Exception {
        assumeServerAtLeast("to_regtype composite resolution", 9, 4);
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS t_addr_rt");
            ddl.execute("DROP TYPE IF EXISTS addr_rt");
            ddl.execute("CREATE TYPE addr_rt AS (street text, zip int)");
            ddl.execute("CREATE TABLE t_addr_rt (id int, a addr_rt)");
            // A field with a comma and quotes exercises the quoting round trip end to end.
            ddl.execute("INSERT INTO t_addr_rt VALUES (1, ROW('12 \"Main\", St', 90210)::addr_rt)");

            warmUp(conn, "SELECT a FROM t_addr_rt WHERE id = 1");
            Struct read;
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT a FROM t_addr_rt WHERE id = 1")) {
                assertTrue(rs.next(), "expected one row");
                read = assertInstanceOf(Struct.class, rs.getObject(1));
            }

            // The Struct read from one row binds back unchanged as a parameter for another.
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO t_addr_rt VALUES (2, ?)")) {
                ps.setObject(1, read);
                assertEquals(1, ps.executeUpdate());
            }
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT count(DISTINCT a), count(*) FROM t_addr_rt")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.getInt(1), "both rows hold the identical composite value");
                assertEquals(2, rs.getInt(2));
            }
        }
    }

    @Test
    void nullCompositeColumnIsNull() throws Exception {
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TYPE IF EXISTS opt_r");
            ddl.execute("CREATE TYPE opt_r AS (label text, n int)");

            String sql = "SELECT NULL::opt_r, ROW(NULL, 7)::opt_r";
            warmUp(conn, sql);
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(sql)) {
                assertTrue(rs.next(), "expected one row");
                assertNull(rs.getObject(1), "SQL NULL composite is a null Struct");
                Struct struct = assertInstanceOf(Struct.class, rs.getObject(2));
                assertArrayEquals(new Object[] {null, 7}, struct.getAttributes());
            }
        }
    }
}
