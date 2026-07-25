package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * The JDBC interleaving contract: result sets from different statements on one connection can be
 * read interleaved (java.sql.Statement prescribes exactly this pattern for interleaved reads).
 * The driver honors it by materializing default (fetch-size 0) result sets at execute time, which
 * returns the connection to idle; a nonzero fetch size opts into portal streaming, which keeps
 * the connection busy until the stream is drained or closed.
 */
class InterleavedResultSetsIT extends AbstractJdbcPostgresIT {

    @Test
    void defaultResultSetsInterleaveAcrossStatements() throws SQLException {
        try (Connection con = connect()) {
            try (Statement outer = con.createStatement();
                    ResultSet rows = outer.executeQuery("select n from generate_series(1, 5) n order by n")) {
                int seen = 0;
                while (rows.next()) {
                    seen++;
                    // The classic pattern: a lookup per row on the SAME connection while the
                    // outer result set is still open.
                    try (PreparedStatement inner = con.prepareStatement("select ?::int * 10");
                            ResultSet lookup = executeWith(inner, rows.getInt(1))) {
                        assertTrue(lookup.next());
                        assertEquals(rows.getInt(1) * 10, lookup.getInt(1));
                    }
                }
                assertEquals(5, seen);
            }
        }
    }

    @Test
    void streamingFetchSizeKeepsTheSingleStreamConstraint() throws SQLException {
        try (Connection con = connect()) {
            con.setAutoCommit(false);
            try (Statement outer = con.createStatement()) {
                outer.setFetchSize(2);
                try (ResultSet rows = outer.executeQuery("select n from generate_series(1, 5) n order by n")) {
                    assertTrue(rows.next());
                    // With an open streaming result the connection is busy: a second query on the
                    // same connection is refused until the stream is drained or closed.
                    try (Statement inner = con.createStatement()) {
                        assertThrows(SQLException.class, () -> inner.executeQuery("select 1"));
                    }
                }
                // Once the streaming result set is closed the connection is usable again.
                try (Statement after = con.createStatement();
                        ResultSet ok = after.executeQuery("select 41 + 1")) {
                    assertTrue(ok.next());
                    assertEquals(42, ok.getInt(1));
                }
            } finally {
                con.rollback();
                con.setAutoCommit(true);
            }
        }
    }

    @Test
    void fetchSizeUnderAutocommitDoesNotStream() throws SQLException {
        // Under autocommit a portal has no transaction to bound it, so a nonzero fetch size must not
        // open a streaming cursor (which would pin the connection busy). pgjdbc treats fetchSize as a
        // harmless hint here and reads the whole result up front; matching that, a second statement
        // on the same connection must succeed while the first result set is still open (F9).
        try (Connection con = connect()) {
            assertTrue(con.getAutoCommit(), "expected autocommit on by default");
            try (Statement outer = con.createStatement()) {
                outer.setFetchSize(2);
                try (ResultSet rows = outer.executeQuery("select n from generate_series(1, 5) n order by n")) {
                    assertTrue(rows.next());
                    // Not busy: interleave a second statement while the first result set is open.
                    try (Statement inner = con.createStatement();
                            ResultSet ok = inner.executeQuery("select 41 + 1")) {
                        assertTrue(ok.next());
                        assertEquals(42, ok.getInt(1));
                    }
                    // The first result set still yields every row.
                    int seen = 1;
                    while (rows.next()) {
                        seen++;
                    }
                    assertEquals(5, seen);
                }
            }
        }
    }

    @Test
    void transactionBoundariesCloseAnOpenStreamingResult() throws SQLException {
        // JDBC cursor rules: ending the transaction closes open cursors. A teardown-style
        // setAutoCommit(true) or commit()/rollback() with a streaming result still open must
        // close the stream and proceed -- not throw "connection is busy" (which leaks the
        // connection and its server-side locks when callers abort on the exception).
        try (Connection con = connect()) {
            con.setAutoCommit(false);
            Statement statement = con.createStatement();
            statement.setFetchSize(2);
            ResultSet rows = statement.executeQuery("select n from generate_series(1, 50) n order by n");
            assertTrue(rows.next());

            con.setAutoCommit(true); // must succeed and close the stream
            assertTrue(rows.isClosed(), "the autocommit change must close the open cursor");

            // The connection is fully usable afterward.
            try (Statement after = con.createStatement();
                    ResultSet ok = after.executeQuery("select 1")) {
                assertTrue(ok.next());
            }

            // Same for commit() and rollback().
            con.setAutoCommit(false);
            Statement second = con.createStatement();
            second.setFetchSize(2);
            ResultSet more = second.executeQuery("select n from generate_series(1, 50) n order by n");
            assertTrue(more.next());
            con.rollback();
            assertTrue(more.isClosed(), "rollback must close the open cursor");
            con.setAutoCommit(true);
        }
    }

    @Test
    void maxRowsCapsTheMaterializedResult() throws SQLException {
        try (Connection con = connect();
                Statement statement = con.createStatement()) {
            statement.setMaxRows(3);
            try (ResultSet rows = statement.executeQuery("select n from generate_series(1, 100) n order by n")) {
                int seen = 0;
                while (rows.next()) {
                    seen++;
                }
                assertEquals(3, seen);
            }
        }
    }

    private static ResultSet executeWith(PreparedStatement statement, int value) throws SQLException {
        statement.setInt(1, value);
        return statement.executeQuery();
    }
}
