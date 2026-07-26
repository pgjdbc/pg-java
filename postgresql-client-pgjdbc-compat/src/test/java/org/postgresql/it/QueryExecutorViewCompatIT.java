package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.QueryExecutor;
import org.postgresql.core.TransactionState;
import org.postgresql.jdbc.AutoSave;

/**
 * {@code getQueryExecutor()} hands out a view onto the connection, not pg-java's execution path.
 * What it answers has to agree with the connection itself, and its mutators have to refuse loudly
 * rather than silently doing nothing -- ported code that flips one of these knobs is relying on a
 * behavior change it will not get.
 */
class QueryExecutorViewCompatIT extends AbstractCompatPostgresIT {

    private static QueryExecutor executor(Connection con) throws SQLException {
        return con.unwrap(BaseConnection.class).getQueryExecutor();
    }

    @Test
    void agreesWithTheConnectionItViews() throws SQLException {
        try (Connection con = connect()) {
            BaseConnection pg = con.unwrap(BaseConnection.class);
            QueryExecutor qe = executor(con);

            assertSame(qe, executor(con), "the view is per connection, not per call");
            assertEquals(pg.getTransactionState(), qe.getTransactionState());
            assertEquals(pg.getAutosave(), qe.getAutoSave());
            assertEquals(con.getMetaData().getDatabaseMajorVersion(), qe.getServerVersionNum() / 10000);

            con.setAutoCommit(false);
            try (Statement stmt = con.createStatement()) {
                stmt.execute("SELECT 1");
            }
            assertEquals(TransactionState.OPEN, qe.getTransactionState());
            assertEquals(pg.getTransactionState(), qe.getTransactionState());
            con.rollback();
        }
    }

    @Test
    void reassertingTheDriversOwnBehaviorIsANoOp() throws SQLException {
        try (Connection con = connect()) {
            QueryExecutor qe = executor(con);
            qe.setFlushCacheOnDdl(true);
            qe.setFlushCacheOnDeallocate(true);
            qe.setAutoSave(qe.getAutoSave());
        }
    }

    @Test
    void askingForBehaviorTheDriverDoesNotHaveThrows() throws SQLException {
        try (Connection con = connect()) {
            QueryExecutor qe = executor(con);
            assertThrows(UnsupportedOperationException.class, () -> qe.setFlushCacheOnDdl(false));
            assertThrows(UnsupportedOperationException.class, () -> qe.setFlushCacheOnDeallocate(false));
            assertThrows(UnsupportedOperationException.class, () -> qe.removeBinarySendOid(600));
            assertThrows(UnsupportedOperationException.class, () -> qe.removeBinaryReceiveOid(600));

            AutoSave other = qe.getAutoSave() == AutoSave.NEVER ? AutoSave.ALWAYS : AutoSave.NEVER;
            assertThrows(UnsupportedOperationException.class, () -> qe.setAutoSave(other));
        }
    }
}
