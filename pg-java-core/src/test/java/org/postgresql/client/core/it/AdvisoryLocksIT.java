package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.Row;

/**
 * Exercises PostgreSQL advisory locks across two real connections started with Testcontainers
 * (ADR-0003). Advisory locks are application-defined locks keyed by a caller-chosen long; they are
 * visible cluster-wide, so a lock taken on one session blocks a try-lock on another. These tests
 * cover the session-scoped {@code pg_try_advisory_lock}/{@code pg_advisory_lock}/
 * {@code pg_advisory_unlock} family and the transaction-scoped {@code pg_advisory_xact_lock} that
 * releases automatically at commit. Distinct keys per test keep the cases independent.
 */
@Timeout(60)
class AdvisoryLocksIT extends AbstractPostgresIT {

    /** Runs {@code SELECT pg_try_advisory_lock(key)} on {@code c} and returns whether it was granted. */
    private static boolean tryLock(CoreConnection c, long key) {
        try (PgResultStream rs = c.execute("SELECT pg_try_advisory_lock(" + key + ")")) {
            assertTrue(rs.next(), "expected one row");
            Row row = rs.currentRow();
            return row.getBoolean(1);
        }
    }

    /** Runs {@code SELECT pg_advisory_unlock(key)} on {@code c} and returns whether a lock was released. */
    private static boolean unlock(CoreConnection c, long key) {
        try (PgResultStream rs = c.execute("SELECT pg_advisory_unlock(" + key + ")")) {
            assertTrue(rs.next(), "expected one row");
            Row row = rs.currentRow();
            return row.getBoolean(1);
        }
    }

    /** Executes {@code sql} for its side effect and closes the resulting stream immediately. */
    private static void run(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            rs.next();
        }
    }

    @Test
    void tryAdvisoryLockIsExclusiveAcrossConnections() {
        long key = 424242L;
        try (CoreConnection a = PgConnections.connect(connectionConfig().build());
                CoreConnection b = PgConnections.connect(connectionConfig().build())) {
            assertTrue(tryLock(a, key), "A should acquire the lock");
            assertFalse(tryLock(b, key), "B must not acquire a lock A holds");
            assertTrue(unlock(a, key), "A should release its lock");
            assertTrue(tryLock(b, key), "B can acquire once A has released");
            assertTrue(unlock(b, key), "B should release its lock");
        }
    }

    @Test
    void sessionLockHeldUntilUnlock() {
        long key2 = 525252L;
        try (CoreConnection a = PgConnections.connect(connectionConfig().build())) {
            // Blocking form, but uncontended here, so it returns immediately.
            run(a, "SELECT pg_advisory_lock(" + key2 + ")");
            long held;
            try (PgResultStream rs = a.execute("SELECT count(*) FROM pg_locks WHERE locktype='advisory'")) {
                assertTrue(rs.next(), "expected one row");
                held = rs.currentRow().getLong(1);
            }
            assertTrue(held >= 1, "the session-held advisory lock should appear in pg_locks");
            assertTrue(unlock(a, key2), "A should release its session lock");
        }
    }

    @Test
    void unlockWithoutLockReturnsFalse() {
        long key = 999999L;
        try (CoreConnection a = PgConnections.connect(connectionConfig().build())) {
            assertFalse(unlock(a, key), "unlocking a lock that was never held returns false");
        }
    }

    @Test
    void xactAdvisoryLockReleasedOnCommit() {
        long key3 = 636363L;
        try (CoreConnection a = PgConnections.connect(connectionConfig().build());
                CoreConnection b = PgConnections.connect(connectionConfig().build())) {
            a.setAutoCommit(false);
            // Transaction-scoped lock: held until A's transaction ends.
            run(a, "SELECT pg_advisory_xact_lock(" + key3 + ")");
            assertFalse(tryLock(b, key3), "B must not acquire a lock held by A's open transaction");
            a.commit();
            assertTrue(tryLock(b, key3), "B can acquire once A's transaction has committed");
            assertTrue(unlock(b, key3), "B should release its lock");
        }
    }

    @Test
    void twoDifferentKeysDoNotConflict() {
        long keyA = 717171L;
        long keyB = 818181L;
        try (CoreConnection a = PgConnections.connect(connectionConfig().build());
                CoreConnection b = PgConnections.connect(connectionConfig().build())) {
            assertTrue(tryLock(a, keyA), "A should acquire keyA");
            assertTrue(tryLock(b, keyB), "B should acquire keyB (a different key)");
            assertTrue(unlock(a, keyA), "A should release keyA");
            assertTrue(unlock(b, keyB), "B should release keyB");
        }
    }
}
