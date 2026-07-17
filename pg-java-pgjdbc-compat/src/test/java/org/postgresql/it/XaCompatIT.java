package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.XAConnection;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import org.junit.jupiter.api.Test;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.TransactionState;
import org.postgresql.xa.PGXADataSource;

/**
 * Exercises the compat {@link PGXADataSource} two-phase commit path and the
 * {@link BaseConnection#getTransactionState()} vendor accessor against a real server.
 */
class XaCompatIT extends AbstractCompatPostgresIT {

    private record TestXid(int fmt, byte[] gtrid, byte[] bqual) implements Xid {
        @Override
        public int getFormatId() {
            return fmt;
        }

        @Override
        public byte[] getGlobalTransactionId() {
            return gtrid;
        }

        @Override
        public byte[] getBranchQualifier() {
            return bqual;
        }
    }

    private PGXADataSource dataSource() {
        PGXADataSource ds = new PGXADataSource();
        ds.setServerName(pgHost());
        ds.setPortNumber(pgPort());
        ds.setDatabaseName(pgDatabase());
        ds.setUser(pgUser());
        ds.setPassword(pgPassword());
        ds.setProperty("sslmode", "disable");
        return ds;
    }

    /** Whether the server permits {@code PREPARE TRANSACTION} (max_prepared_transactions > 0). */
    private static boolean preparedTransactionsEnabled() throws SQLException {
        try (Connection con = connect();
                Statement st = con.createStatement();
                ResultSet rs = st.executeQuery("SHOW max_prepared_transactions")) {
            return rs.next() && rs.getInt(1) > 0;
        }
    }

    @Test
    void twoPhaseCommitPersistsAcrossPrepareAndCommit() throws Exception {
        assumeTrue(
                preparedTransactionsEnabled(),
                "two-phase commit needs the server started with max_prepared_transactions > 0");
        PGXADataSource ds = dataSource();
        XAConnection xaConn = ds.getXAConnection();
        try {
            XAResource xa = xaConn.getXAResource();
            Connection con = xaConn.getConnection();
            try (Statement st = con.createStatement()) {
                st.execute("DROP TABLE IF EXISTS xa_it");
                st.execute("CREATE TABLE xa_it (v int)");
            }
            Xid xid = new TestXid(1, new byte[] {1, 2, 3}, new byte[] {4, 5, 6});
            xa.start(xid, XAResource.TMNOFLAGS);
            try (Statement st = con.createStatement()) {
                st.executeUpdate("INSERT INTO xa_it VALUES (42)");
            }
            xa.end(xid, XAResource.TMSUCCESS);
            int prepared = xa.prepare(xid);
            assertTrue(prepared == XAResource.XA_OK || prepared == XAResource.XA_RDONLY);
            xa.commit(xid, false);

            try (Statement st = con.createStatement();
                    ResultSet rs = st.executeQuery("SELECT v FROM xa_it")) {
                assertTrue(rs.next());
                assertEquals(42, rs.getInt(1));
            }
        } finally {
            xaConn.close();
        }
    }

    @Test
    void getTransactionStateReflectsTheBlock() throws SQLException {
        try (Connection con = connect()) {
            con.setAutoCommit(true);
            assertEquals(TransactionState.IDLE, con.unwrap(BaseConnection.class).getTransactionState());
            con.setAutoCommit(false);
            try (Statement st = con.createStatement()) {
                st.executeQuery("SELECT 1").close();
            }
            assertEquals(TransactionState.OPEN, con.unwrap(BaseConnection.class).getTransactionState());
            con.rollback();
            assertEquals(TransactionState.IDLE, con.unwrap(BaseConnection.class).getTransactionState());
        }
    }
}
