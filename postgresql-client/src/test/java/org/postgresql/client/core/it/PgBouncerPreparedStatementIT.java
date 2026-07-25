package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Verifies the driver's pooler-compatible mode (ADR-0013, {@code docs/pooler-compatibility.md})
 * never accumulates server-side named prepared statements when run through a real PgBouncer in
 * {@code transaction} pooling mode, while parameterized queries still return correct results.
 *
 * <p>In transaction pooling each client transaction can land on a different backend session, so a
 * named prepared statement created on one backend would be invisible (or stale) on the next. The
 * {@link org.postgresql.client.core.PgConnectionConfig.Builder#poolerCompatible()} mode sidesteps this
 * entirely by using the unnamed-statement extended-protocol path only (prepareThreshold=0,
 * preparedStatementCacheQueries=0): the driver never assigns a server-side name, so the backend
 * never registers an entry in {@code pg_prepared_statements}.
 *
 * <p>The core guarantee asserted here is deterministic and independent of which backend the pooler
 * routes any given transaction to: because the driver never names a statement in this mode, a
 * {@code SELECT count(*) FROM pg_prepared_statements} observes zero on whatever backend session is
 * serving the call. We deliberately do NOT assert backend PID stability or cross-statement session
 * state, since a single warm client frequently reuses the same backend and such assertions would be
 * flaky.
 */
@Timeout(120)
class PgBouncerPreparedStatementIT extends AbstractPgBouncerIT {

    /** Counts the named prepared statements registered on the backend serving this call. */
    private static long preparedCount(CoreConnection c) {
        try (PgResultStream rs = c.execute("SELECT count(*) FROM pg_prepared_statements")) {
            assertTrue(rs.next(), "expected one row");
            Long value = rs.currentRow().getLong(1);
            assertTrue(value != null, "expected non-null count");
            return value;
        }
    }

    @Test
    void preparedThresholdPromotionDisabled() {
        // The same parameterized SQL text is executed many times with different values. In a normal
        // (non-pooler) mode this repetition would eventually promote the statement to a server-side
        // named prepared statement. Under poolerCompatible() promotion is disabled, so no named
        // statement is ever created and the per-backend count stays at zero throughout.
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            for (int i = 0; i < 20; i++) {
                try (PgResultStream rs = c.execute("SELECT $1::int", List.<Object>of(i))) {
                    assertTrue(rs.next(), "expected one row for i=" + i);
                    assertEquals(i, rs.currentRow().getInt(1), "value should round-trip for i=" + i);
                }
                assertEquals(
                        0L,
                        preparedCount(c),
                        "poolerCompatible() must never create a server-side named prepared statement (i=" + i + ")");
            }
        }
    }

    @Test
    void parameterizedResultsRemainCorrect() {
        // Confirms the unnamed-only extended protocol returns correct results through the pooler for
        // distinct parameterized queries.
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            try (PgResultStream rs = c.execute("SELECT $1::text || $2::text", List.<Object>of("pg", "java"))) {
                assertTrue(rs.next(), "expected one row");
                assertEquals("pgjava", rs.currentRow().getString(1));
            }
            try (PgResultStream rs = c.execute("SELECT $1::int * $2::int", List.<Object>of(6, 7))) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(42, rs.currentRow().getInt(1));
            }
        }
    }
}
