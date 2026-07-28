package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * Generated keys requested by column index (N3.10). {@code RETURNING *} yields the table's columns
 * in declaration order, so a JDBC "column index in the table" is that position in the result and
 * the key set can be narrowed without a catalog round trip.
 */
class GeneratedKeysByIndexIT extends AbstractJdbcPostgresIT {

    /** id serial, label text, tag text -- three columns, so a projection is observable. */
    private static void createTable(Connection con, String name) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + name);
            st.execute("CREATE TABLE " + name + "(id serial primary key, label text, tag text)");
        }
    }

    private static void drop(Connection con, String name) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute("DROP TABLE IF EXISTS " + name);
        }
    }

    @Test
    void statementReturnsOnlyTheRequestedColumn() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_one");
            try (Statement st = con.createStatement()) {
                st.executeUpdate("INSERT INTO gk_one(label, tag) VALUES ('a', 'x')", new int[] {1});
                try (ResultSet keys = st.getGeneratedKeys()) {
                    assertEquals(1, keys.getMetaData().getColumnCount());
                    assertEquals("id", keys.getMetaData().getColumnLabel(1));
                    assertTrue(keys.next());
                    assertEquals(1, keys.getInt(1));
                    assertFalse(keys.next());
                }
            }
            drop(con, "gk_one");
        }
    }

    /** Several ordinals, given out of table order: the caller's order is the output order. */
    @Test
    void statementHonorsTheRequestedOrder() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_order");
            try (Statement st = con.createStatement()) {
                st.executeUpdate("INSERT INTO gk_order(label, tag) VALUES ('a', 'x')", new int[] {3, 1});
                try (ResultSet keys = st.getGeneratedKeys()) {
                    assertEquals(2, keys.getMetaData().getColumnCount());
                    assertEquals("tag", keys.getMetaData().getColumnLabel(1));
                    assertEquals("id", keys.getMetaData().getColumnLabel(2));
                    assertTrue(keys.next());
                    assertEquals("x", keys.getString(1));
                    assertEquals(1, keys.getInt(2));
                }
            }
            drop(con, "gk_order");
        }
    }

    @Test
    void preparedStatementNarrowsTheSameWay() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_prepared");
            try (PreparedStatement ps =
                    con.prepareStatement("INSERT INTO gk_prepared(label, tag) VALUES (?, ?)", new int[] {2})) {
                ps.setString(1, "hello");
                ps.setString(2, "ignored");
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    assertEquals(1, keys.getMetaData().getColumnCount());
                    assertEquals("label", keys.getMetaData().getColumnLabel(1));
                    assertTrue(keys.next());
                    assertEquals("hello", keys.getString(1));
                }
            }
            drop(con, "gk_prepared");
        }
    }

    /** A multi-row insert narrows every row, not just the first. */
    @Test
    void narrowsEveryRow() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_many");
            try (Statement st = con.createStatement()) {
                st.executeUpdate("INSERT INTO gk_many(label, tag) VALUES ('a', 'x'), ('b', 'y')", new int[] {2});
                try (ResultSet keys = st.getGeneratedKeys()) {
                    assertEquals(1, keys.getMetaData().getColumnCount());
                    assertTrue(keys.next());
                    assertEquals("a", keys.getString(1));
                    assertTrue(keys.next());
                    assertEquals("b", keys.getString(1));
                    assertFalse(keys.next());
                }
            }
            drop(con, "gk_many");
        }
    }

    @Test
    void anOutOfRangeIndexIsRejected() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_range");
            try (Statement st = con.createStatement()) {
                SQLException e = assertThrows(
                        SQLException.class,
                        () -> st.executeUpdate("INSERT INTO gk_range(label) VALUES ('a')", new int[] {9}));
                assertTrue(e.getMessage().contains("out of range"), e.getMessage());
            }
            drop(con, "gk_range");
        }
    }

    /** An empty array asks for no keys at all, which is a plain execute (pgjdbc's reading). */
    @Test
    void anEmptyIndexArrayRequestsNoKeys() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_empty");
            try (Statement st = con.createStatement()) {
                assertEquals(1, st.executeUpdate("INSERT INTO gk_empty(label) VALUES ('a')", new int[0]));
                try (ResultSet keys = st.getGeneratedKeys()) {
                    assertFalse(keys.next());
                }
            }
            drop(con, "gk_empty");
        }
    }

    /** By-name targeting is unaffected: it builds an explicit RETURNING list rather than narrowing. */
    @Test
    void byNameTargetingStillWorks() throws SQLException {
        try (Connection con = connect()) {
            createTable(con, "gk_named");
            try (Statement st = con.createStatement()) {
                st.executeUpdate("INSERT INTO gk_named(label) VALUES ('a')", new String[] {"id"});
                try (ResultSet keys = st.getGeneratedKeys()) {
                    assertEquals(1, keys.getMetaData().getColumnCount());
                    assertTrue(keys.next());
                    assertEquals(1, keys.getInt("id"));
                }
            }
            drop(con, "gk_named");
        }
    }
}
