package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code Statement.getMoreResults} over a multi-statement execute (N3.8). A simple query runs every
 * statement in the string, so {@code execute("select 1; select 2")} produces two results; JDBC walks
 * them with {@code getResultSet}/{@code getUpdateCount} and {@code getMoreResults}, where a
 * {@code false} from the latter means "no more" only when the update count is also -1.
 */
class MultipleResultsIT extends AbstractJdbcPostgresIT {

    @Test
    void walksTwoRowResults() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            assertTrue(st.execute("select 1 as a; select 2 as b"));
            try (ResultSet rs = st.getResultSet()) {
                assertEquals("a", rs.getMetaData().getColumnLabel(1));
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
                assertFalse(rs.next());
            }
            assertTrue(st.getMoreResults());
            try (ResultSet rs = st.getResultSet()) {
                assertEquals("b", rs.getMetaData().getColumnLabel(1));
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
            assertFalse(st.getMoreResults());
            assertEquals(-1, st.getUpdateCount());
            assertNull(st.getResultSet());
        }
    }

    /** A row result, a command, and a row result: update counts and result sets interleave. */
    @Test
    void walksACommandBetweenTwoRowResults() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            st.execute("create temporary table more_results(id int)");
            assertTrue(st.execute("select 1; insert into more_results values (1),(2),(3); select 2"));
            assertEquals(-1, st.getUpdateCount());

            assertFalse(st.getMoreResults()); // the INSERT is an update, not a result set
            assertEquals(3, st.getUpdateCount());
            assertNull(st.getResultSet());

            assertTrue(st.getMoreResults());
            assertEquals(-1, st.getUpdateCount());
            try (ResultSet rs = st.getResultSet()) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
            assertFalse(st.getMoreResults());
            assertEquals(-1, st.getUpdateCount());
        }
    }

    /** All-command execution: executeUpdate reports the first count, getMoreResults walks the rest. */
    @Test
    void walksTwoCommandResults() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            st.execute("create temporary table more_commands(id int)");
            assertFalse(st.execute("insert into more_commands values (1),(2); insert into more_commands values (3)"));
            assertEquals(2, st.getUpdateCount());
            assertFalse(st.getMoreResults());
            assertEquals(1, st.getUpdateCount());
            assertFalse(st.getMoreResults());
            assertEquals(-1, st.getUpdateCount());
        }
    }

    /**
     * The connection is idle once execute returns: every result is buffered up front, so another
     * statement can run before the later results are read.
     */
    @Test
    void laterResultsSurviveAnotherStatement() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement();
                Statement other = con.createStatement()) {
            assertTrue(st.execute("select 1 as a; select 2 as b"));
            try (ResultSet rs = other.executeQuery("select 42")) {
                assertTrue(rs.next());
                assertEquals(42, rs.getInt(1));
            }
            assertTrue(st.getMoreResults());
            try (ResultSet rs = st.getResultSet()) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
        }
    }

    /** KEEP_CURRENT_RESULT leaves the previous result set open while the next one becomes current. */
    @Test
    void keepCurrentResultLeavesThePreviousOneOpen() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            assertTrue(st.execute("select 1 as a; select 2 as b"));
            ResultSet first = st.getResultSet();
            assertTrue(st.getMoreResults(Statement.KEEP_CURRENT_RESULT));
            assertFalse(first.isClosed());
            assertTrue(first.next());
            assertEquals(1, first.getInt(1));
            try (ResultSet second = st.getResultSet()) {
                assertTrue(second.next());
                assertEquals(2, second.getInt(1));
            }
            first.close();
        }
    }

    /** The default CLOSE_CURRENT_RESULT closes the result set the caller is moving off. */
    @Test
    void closeCurrentResultClosesThePreviousOne() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            assertTrue(st.execute("select 1 as a; select 2 as b"));
            ResultSet first = st.getResultSet();
            assertTrue(st.getMoreResults());
            assertTrue(first.isClosed());
        }
    }

    /** Starting a new execution discards results the caller never read. */
    @Test
    void reExecutingDiscardsUnreadResults() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            assertTrue(st.execute("select 1 as a; select 2 as b"));
            assertTrue(st.execute("select 7 as c"));
            try (ResultSet rs = st.getResultSet()) {
                assertTrue(rs.next());
                assertEquals(7, rs.getInt(1));
            }
            assertFalse(st.getMoreResults());
        }
    }
}
