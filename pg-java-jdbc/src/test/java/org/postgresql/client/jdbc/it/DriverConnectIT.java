package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/** The pg-java JDBC driver connects via DriverManager and runs a trivial query end to end (N3.6). */
class DriverConnectIT extends AbstractJdbcPostgresIT {

    @Test
    void connectsAndRunsSelectOne() throws Exception {
        try (Connection conn = connect()) {
            assertTrue(conn.isValid(2));
            assertTrue(conn.getAutoCommit());
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void isValidRejectsNegativeTimeout() throws Exception {
        try (Connection conn = connect()) {
            assertThrows(SQLException.class, () -> conn.isValid(-1));
        }
    }

    @Test
    void isValidHonorsTimeoutAndZeroIsUnbounded() throws Exception {
        try (Connection conn = connect()) {
            // A positive timeout is now threaded into the bounded core read (F17).
            assertTrue(conn.isValid(2));
            // 0 means "no timeout applied" per the JDBC contract.
            assertTrue(conn.isValid(0));
        }
    }

    @Test
    void invalidResultSetParamsAreRejected() throws Exception {
        // Unknown ResultSet type/concurrency/holdability values are invalid parameters (22023),
        // as pgjdbc rejects them (pgjdbc-suite ResultSetTest.testCreateStatementWithInvalid*).
        try (Connection conn = connect()) {
            SQLException e = assertThrows(SQLException.class, () -> conn.createStatement(-1, -1, -1));
            assertEquals("22023", e.getSQLState());
            e = assertThrows(
                    SQLException.class, () -> conn.createStatement(java.sql.ResultSet.TYPE_SCROLL_INSENSITIVE, -1));
            assertEquals("22023", e.getSQLState());
            e = assertThrows(SQLException.class, () -> conn.prepareStatement("SELECT 1", -1, -1, -1));
            assertEquals("22023", e.getSQLState());
            e = assertThrows(SQLException.class, () -> conn.prepareCall("SELECT 1", -1, -1, -1));
            assertEquals("22023", e.getSQLState());
        }
    }

    @Test
    void getTransactionIsolationReflectsSqlLevelSet() throws Exception {
        // The level can change via SQL, invisibly to any client-side cache, so the getter asks the
        // server (as pgjdbc does): SET TRANSACTION as the transaction's first statement, the
        // SET SESSION form, and the JDBC setter must all be reflected.
        try (Connection conn = connect()) {
            assertEquals(Connection.TRANSACTION_READ_COMMITTED, conn.getTransactionIsolation());

            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("SET TRANSACTION ISOLATION LEVEL SERIALIZABLE");
                assertEquals(Connection.TRANSACTION_SERIALIZABLE, conn.getTransactionIsolation());
            }
            conn.commit();
            // The SET TRANSACTION form was transaction-scoped; back to the session default.
            assertEquals(Connection.TRANSACTION_READ_COMMITTED, conn.getTransactionIsolation());
            conn.commit(); // the getter's SHOW opened a transaction; end it so the next SET is first

            // The SET SESSION form, asserted inside the same open transaction (in autocommit each
            // statement is its own transaction, where the server itself reports the default).
            try (Statement st = conn.createStatement()) {
                st.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ");
                assertEquals(Connection.TRANSACTION_REPEATABLE_READ, conn.getTransactionIsolation());
            }
            conn.commit();
            conn.setAutoCommit(true);

            conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT 1")) {
                // Inside a transaction opened by the JDBC-configured level.
                assertEquals(Connection.TRANSACTION_SERIALIZABLE, conn.getTransactionIsolation());
            }
            conn.commit();
        }
    }
}
