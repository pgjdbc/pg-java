package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.protocol.message.TransactionStatus;

/**
 * Exercises the connection-reuse and error-recovery patterns an external connection pool drives,
 * against a real PostgreSQL. The driver ships no built-in pool (ADR-0003); a pooler recycles a
 * borrowed connection by calling {@code reset()} (rollback + DISCARD ALL) and revalidating it with
 * {@code isValid()} (ADR-0013). Where {@link ConnectionLifecycleIT} covers the single-shot
 * primitives in isolation, this suite goes deeper into high-churn reuse cycles and recovery after
 * statement and transaction failures.
 *
 * <p>Each test opens a fresh connection so a cycle's outcome is never masked by leftover state.
 */
@Timeout(120)
class PoolReuseResilienceIT extends AbstractPostgresIT {

    /** Opens a fresh connection wired to the shared container. */
    private static CoreConnection open() {
        return PgConnections.connect(connectionConfig().build());
    }

    /** Runs a single-column, single-row int query and returns the value. */
    private static int queryInt(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            assertTrue(rs.next(), "expected one row from: " + sql);
            return rs.currentRow().getInt(1);
        }
    }

    /**
     * Consumes a result stream to completion. A server error on a row-producing statement surfaces
     * from {@link PgResultStream#next()}, not from {@code execute()} or {@code close()}, so callers
     * wrap this in {@code assertThrows} to assert a failing statement.
     */
    private static void consume(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            while (rs.next()) {
                // drain; the server error surfaces here
            }
        }
    }

    @Test
    void resetAndRevalidateManyCycles() {
        try (CoreConnection c = open()) {
            for (int i = 0; i < 50; i++) {
                assertEquals(i, queryInt(c, "SELECT " + i), "query returns its input on cycle " + i);
                c.reset();
                assertTrue(c.isValid(), "connection revalidates after reset on cycle " + i);
            }
            assertEquals(1, queryInt(c, "SELECT 1"), "connection still works after 50 reset cycles");
        }
    }

    @Test
    void resetClearsTempTablesAcrossReuse() {
        try (CoreConnection c = open()) {
            c.execute("CREATE TEMP TABLE pr_t(x int)").close();
            c.execute("INSERT INTO pr_t(x) VALUES (42)").close();
            assertEquals(1, queryInt(c, "SELECT count(*) FROM pr_t"), "temp table holds the inserted row");

            // DISCARD ALL drops the temp table.
            c.reset();
            assertThrows(PgException.class, () -> consume(c, "SELECT x FROM pr_t"));

            // Reuse works: the table can be recreated and used again on the same connection.
            c.execute("CREATE TEMP TABLE pr_t(x int)").close();
            c.execute("INSERT INTO pr_t(x) VALUES (7)").close();
            assertEquals(7, queryInt(c, "SELECT x FROM pr_t"), "recreated temp table is usable after reset");
        }
    }

    @Test
    void resetRollsBackOpenTransaction() {
        try (CoreConnection c = open()) {
            c.setAutoCommit(false);
            // Begin work inside the lazily-opened transaction, but never commit it.
            c.execute("CREATE TEMP TABLE pr_tx(x int)").close();
            c.execute("INSERT INTO pr_tx(x) VALUES (1)").close();
            assertEquals(
                    TransactionStatus.IN_TRANSACTION,
                    c.transactionStatus(),
                    "uncommitted work leaves the transaction in progress");

            c.reset();

            // reset() rolled the transaction back; we only assert it is no longer in progress and the
            // connection is usable. reset() does not promise to flip autoCommit back on.
            assertEquals(
                    TransactionStatus.IDLE,
                    c.transactionStatus(),
                    "reset rolls back the open transaction to the idle state");
            assertEquals(1, queryInt(c, "SELECT 1"), "connection is usable after reset rolls back the transaction");
        }
    }

    @Test
    void recoverAfterStatementError() {
        try (CoreConnection c = open()) {
            // A division-by-zero error surfaces while consuming the stream.
            assertThrows(PgException.class, () -> consume(c, "SELECT 1/0"));

            // In autocommit each statement is its own transaction, so the next one runs cleanly
            // without an intervening reset().
            assertEquals(1, queryInt(c, "SELECT 1"), "autocommit connection recovers without reset");
        }
    }

    @Test
    void resetAfterAbortedTransactionRestores() {
        try (CoreConnection c = open()) {
            c.setAutoCommit(false);
            // Failing inside a transaction aborts it; subsequent queries are rejected until rollback.
            assertThrows(PgException.class, () -> consume(c, "SELECT 1/0"));
            assertThrows(
                    PgException.class, () -> consume(c, "SELECT 1"), "aborted transaction rejects further queries");

            // reset() rolls the aborted transaction back, restoring a usable connection.
            c.reset();
            assertEquals(1, queryInt(c, "SELECT 1"), "connection is usable again after reset clears the aborted state");
            assertTrue(c.isValid(), "connection revalidates after reset clears the aborted state");
        }
    }

    @Test
    void isValidIsRepeatable() {
        try (CoreConnection c = open()) {
            for (int i = 0; i < 10; i++) {
                assertTrue(c.isValid(), "isValid is repeatable on a healthy connection, call " + i);
                assertEquals(i, queryInt(c, "SELECT " + i), "interleaved query still works on call " + i);
            }
        }
    }

    @Test
    void manySequentialConnections() {
        for (int i = 0; i < 20; i++) {
            try (CoreConnection c = open()) {
                assertEquals(1, queryInt(c, "SELECT 1"), "fresh connection " + i + " works");
            }
        }
    }
}
