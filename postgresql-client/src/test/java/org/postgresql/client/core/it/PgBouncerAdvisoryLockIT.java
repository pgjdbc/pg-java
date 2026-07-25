package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Demonstrates the pooling-safe advisory-lock pattern through a real PgBouncer in
 * {@code transaction} pooling mode (ADR-0013, {@code docs/pooler-compatibility.md}).
 *
 * <p>Under transaction pooling the backend session is pinned to a client only for the duration
 * of an open transaction; at COMMIT or ROLLBACK the backend is returned to the pool and the next
 * transaction may land on a different backend. Transaction-scoped advisory locks
 * ({@code pg_advisory_xact_lock} / {@code pg_try_advisory_xact_lock}) acquired inside a
 * transaction are held only for that pinned transaction and are released automatically when the
 * transaction ends, so they are safe under transaction pooling.
 *
 * <p>By contrast, session-scoped advisory locks ({@code pg_advisory_lock}) held across statements
 * outside a transaction are NOT safe under transaction pooling: the backend that holds the lock
 * may be handed to another client before the holder releases it, and a later statement from the
 * original client may execute on a different backend entirely. That unsupported case is
 * deliberately NOT asserted here.
 *
 * <p>Determinism note: every test acquires the lock AND observes {@code pg_locks} within the same
 * open transaction, because the backend is pinned only inside a transaction. All assertions stay
 * within a single connection's transactions so they do not depend on which backend the pooler
 * happens to select.
 */
@Timeout(120)
class PgBouncerAdvisoryLockIT extends AbstractPgBouncerIT {

    @Test
    void xactAdvisoryLockHeldWithinTransactionAndReleasedAtCommit() {
        long key = 7700001L;
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            // Acquire the transaction-scoped lock and observe it within the SAME transaction,
            // because the backend is pinned to this client only while the transaction is open.
            connection.begin();
            try (PgResultStream rs = connection.execute("SELECT pg_advisory_xact_lock(" + key + ")")) {
                assertTrue(rs.next(), "expected one row from pg_advisory_xact_lock");
            }
            try (PgResultStream rs = connection.execute("SELECT count(*) FROM pg_locks WHERE locktype='advisory'")) {
                assertTrue(rs.next(), "expected one row from pg_locks count");
                assertTrue(
                        rs.currentRow().getLong(1) >= 1,
                        "the transaction-scoped advisory lock should appear in pg_locks while held");
            }
            connection.commit();

            // The lock was auto-released at commit, so a fresh transaction can take it again.
            connection.begin();
            try (PgResultStream rs = connection.execute("SELECT pg_try_advisory_xact_lock(" + key + ")")) {
                assertTrue(rs.next(), "expected one row from pg_try_advisory_xact_lock");
                assertTrue(
                        rs.currentRow().getBoolean(1),
                        "the lock should be acquirable again after the prior transaction committed");
            }
            connection.commit();
        }
    }

    @Test
    void tryXactAdvisoryLockSucceedsInFreshTransaction() {
        long key2 = 7700002L;
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();
            try (PgResultStream rs = connection.execute("SELECT pg_try_advisory_xact_lock(" + key2 + ")")) {
                assertTrue(rs.next(), "expected one row from pg_try_advisory_xact_lock");
                assertTrue(rs.currentRow().getBoolean(1), "an uncontended transaction-scoped lock should be granted");
            }
            connection.commit();
        }
    }

    @Test
    void twoSequentialTransactionsCanEachAcquireSameXactKey() {
        long key3 = 7700003L;
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            // Transaction A acquires the lock and commits, releasing it at the transaction boundary.
            connection.begin();
            try (PgResultStream rs = connection.execute("SELECT pg_advisory_xact_lock(" + key3 + ")")) {
                assertTrue(rs.next(), "expected one row from pg_advisory_xact_lock");
            }
            connection.commit();

            // Transaction B on the same connection can take the same key, proving the lock did
            // not leak past A's transaction boundary.
            connection.begin();
            try (PgResultStream rs = connection.execute("SELECT pg_try_advisory_xact_lock(" + key3 + ")")) {
                assertTrue(rs.next(), "expected one row from pg_try_advisory_xact_lock");
                assertTrue(rs.currentRow().getBoolean(1), "the same key should be acquirable in a later transaction");
            }
            connection.commit();
        }
    }
}
