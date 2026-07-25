package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.IsolationLevel;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.protocol.message.TransactionStatus;

/**
 * Exercises transaction control against a real PostgreSQL: autocommit semantics, explicit
 * begin/commit/rollback, recovery from an aborted transaction, transaction-status transitions,
 * and isolation-level selection (ADR-0003). Each test uses a fresh connection so autocommit and
 * transaction state never leak between cases.
 */
@Timeout(60)
class TransactionsIT extends AbstractPostgresIT {

    /** Runs {@code sql} for its side effects, draining and releasing the result stream. */
    private static void exec(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            while (rs.next()) {
                // drain
            }
        }
    }

    /** Counts the rows in {@code table}. */
    private static long count(CoreConnection c, String table) {
        try (PgResultStream rs = c.execute("SELECT count(*) FROM " + table)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1);
        }
    }

    /** Creates a per-connection temp table {@code t} with a single integer column. */
    private static void createTempTable(CoreConnection c) {
        exec(c, "CREATE TEMP TABLE t (id int)");
    }

    @Test
    void autoCommitPersistsEachStatement() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            assertTrue(c.isAutoCommit());
            createTempTable(c);
            exec(c, "INSERT INTO t (id) VALUES (1)");
            // With autocommit on the insert is its own committed transaction and is visible at once.
            assertEquals(1L, count(c, "t"));
        }
    }

    @Test
    void rollbackDiscardsChanges() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            createTempTable(c);
            c.setAutoCommit(false);
            exec(c, "INSERT INTO t (id) VALUES (1)");
            c.rollback();
            assertEquals(0L, count(c, "t"));
        }
    }

    @Test
    void commitPersistsChanges() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            createTempTable(c);
            c.setAutoCommit(false);
            exec(c, "INSERT INTO t (id) VALUES (1)");
            c.commit();
            assertEquals(1L, count(c, "t"));
        }
    }

    @Test
    void explicitBeginCommit() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            createTempTable(c);
            c.begin();
            exec(c, "INSERT INTO t (id) VALUES (42)");
            c.commit();
            assertEquals(1L, count(c, "t"));
        }
    }

    @Test
    void abortedTransactionRecoversAfterRollback() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.setAutoCommit(false);
            // A division by zero aborts the transaction block on the server.
            assertThrows(PgException.class, () -> exec(c, "SELECT 1/0"));
            assertEquals(TransactionStatus.FAILED, c.transactionStatus());
            // Until a rollback, every further command is rejected in the failed-transaction state.
            assertThrows(PgException.class, () -> exec(c, "SELECT 1"));
            c.rollback();
            // After the rollback the connection is usable again.
            assertEquals(TransactionStatus.IDLE, c.transactionStatus());
            try (PgResultStream rs = c.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void transactionStatusReflectsState() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            assertEquals(TransactionStatus.IDLE, c.transactionStatus());
            c.begin();
            assertEquals(TransactionStatus.IN_TRANSACTION, c.transactionStatus());
            exec(c, "SELECT 1");
            assertEquals(TransactionStatus.IN_TRANSACTION, c.transactionStatus());
            c.commit();
            assertEquals(TransactionStatus.IDLE, c.transactionStatus());
        }
    }

    @Test
    void isolationLevelCanBeSet() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.setTransactionIsolation(IsolationLevel.SERIALIZABLE);
            assertEquals(IsolationLevel.SERIALIZABLE, c.transactionIsolation());
            c.begin();
            try (PgResultStream rs = c.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
            c.commit();
            assertFalse(c.isBroken());
        }
    }
}
