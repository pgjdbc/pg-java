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
 * Exercises the lifecycle and eviction of server-prepared statements against a real PostgreSQL
 * (ADR-0012 prepared-statement/query-mode policy, ADR-0003). Where {@link StatementCachingIT}
 * confirms that promotion happens after {@code prepareThreshold} and that results stay correct
 * across the prepare boundary, this suite watches what happens AFTER promotion: explicit
 * server-side deallocation, bounded-cache eviction under churn, the heavily-distinct
 * first-execution path, and per-session isolation of the {@code pg_prepared_statements} view.
 *
 * <p>Each test uses a fresh connection and fully drains every result stream (try-with-resources)
 * so the connection is idle between calls and the per-session view reflects a quiescent state.
 */
@Timeout(60)
class PreparedStatementLifecycleIT extends AbstractPostgresIT {

    /** Counts the prepared statements currently registered for this session. */
    private static long preparedCount(CoreConnection c) {
        try (PgResultStream rs = c.execute("SELECT count(*) FROM pg_prepared_statements")) {
            assertTrue(rs.next(), "expected one row");
            Long value = rs.currentRow().getLong(1);
            assertTrue(value != null, "expected non-null count");
            return value;
        }
    }

    /** Reads the single int4 scalar produced by binding {@code params} to {@code sql}. */
    private static int scalarInt(CoreConnection c, String sql, List<Object> params) {
        try (PgResultStream rs = c.execute(sql, params)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    @Test
    void deallocateAllClearsServerPreparedStatements() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            // Two distinct SQL texts, each executed enough times to be promoted to server-prepared.
            for (int i = 0; i < 3; i++) {
                assertEquals(i, scalarInt(c, "SELECT $1::int4", List.of(i)));
            }
            for (int i = 0; i < 3; i++) {
                try (PgResultStream rs = c.execute("SELECT $1::text", List.of("v" + i))) {
                    assertTrue(rs.next(), "expected one row");
                    assertEquals("v" + i, rs.currentRow().get(1, String.class));
                }
            }
            assertTrue(preparedCount(c) >= 1, "expected at least one server-prepared statement before DEALLOCATE ALL");

            c.execute("DEALLOCATE ALL").close();

            // The server view must be empty afterward. The driver's own cache may still hold
            // names, but the server has dropped every prepared statement for this session.
            assertEquals(
                    0L, preparedCount(c), "DEALLOCATE ALL must clear every server-prepared statement for the session");
        }
    }

    @Test
    void cacheEvictionWithSmallCache() {
        // Cache holds at most 2 server-prepared statements; promotion happens on the first reuse.
        try (CoreConnection c = PgConnections.connect(connectionConfig()
                .prepareThreshold(1)
                .preparedStatementCacheQueries(2)
                .build())) {
            // Many distinct SQL texts, each prepared. With a bounded cache, preparing a new
            // statement must evict (and server-side deallocate) an older one, so the server's
            // count cannot grow unbounded.
            for (int k = 0; k < 10; k++) {
                String sql = "SELECT $1::int4 + " + k;
                for (int i = 0; i < 3; i++) {
                    assertEquals(i + k, scalarInt(c, sql, List.of(i)), "k=" + k + " i=" + i);
                }
            }
            assertTrue(
                    preparedCount(c) <= 3,
                    "bounded cache (size 2) must evict and deallocate old statements; " + "server count stayed at "
                            + preparedCount(c));
        }
    }

    @Test
    void resultsCorrectAcrossManyDistinctStatements() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // 20 distinct SQL texts run once each: exercises the first-execution / non-cached path.
            for (int k = 0; k < 20; k++) {
                String sql = "SELECT $1::int4 + " + k;
                assertEquals(100 + k, scalarInt(c, sql, List.of(100)), "distinct statement k=" + k);
            }
        }
    }

    @Test
    void preparedStatementsArerPerConnection() {
        try (CoreConnection a = PgConnections.connect(
                        connectionConfig().prepareThreshold(1).build());
                CoreConnection b = PgConnections.connect(
                        connectionConfig().prepareThreshold(1).build())) {
            // Prepare a statement on connection A only (run it twice to cross the threshold).
            for (int i = 0; i < 2; i++) {
                assertEquals(i, scalarInt(a, "SELECT $1::int4", List.of(i)));
            }
            assertTrue(preparedCount(a) >= 1, "connection A should have at least one server-prepared statement");
            assertEquals(0L, preparedCount(b), "pg_prepared_statements is per session; connection B must see none");
        }
    }
}
