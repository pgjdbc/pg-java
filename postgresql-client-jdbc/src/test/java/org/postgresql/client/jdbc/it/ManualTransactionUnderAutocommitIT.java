package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Under autocommit a caller may still open a transaction block with BEGIN. Once a statement in it
 * fails, rollback() is refused (autocommit is on), so a typed ROLLBACK, COMMIT or END must reach
 * the server and end the block, and anything else gets the server's own 25P02.
 */
class ManualTransactionUnderAutocommitIT extends AbstractJdbcPostgresIT {

    private static void failInsideBegin(Statement st) {
        assertThrows(SQLException.class, () -> {
            st.execute("begin");
            st.execute("select 1 / 0");
        });
    }

    private static void assertUsable(Statement st) throws SQLException {
        try (ResultSet rs = st.executeQuery("select 1")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"rollback", "abort", "commit", "end"})
    void aTypedCommandEndsTheFailedBlock(String command) throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            failInsideBegin(st);
            st.execute(command);
            assertUsable(st);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"rollback", "commit"})
    void aPreparedCommandEndsTheFailedBlock(String command) throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            failInsideBegin(st);
            try (PreparedStatement ps = con.prepareStatement(command)) {
                ps.execute();
            }
            assertUsable(st);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"select 1", "savepoint s1"})
    void otherStatementsGetTheServerError(String sql) throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement()) {
            failInsideBegin(st);
            SQLException e = assertThrows(SQLException.class, () -> st.execute(sql));
            // An aborted transaction is not a broken connection: a pool must not evict it.
            assertEquals("25P02", e.getSQLState());
            assertFalse(
                    e instanceof SQLNonTransientConnectionException,
                    e.getClass().getName());
            st.execute("rollback");
            assertUsable(st);
        }
    }
}
