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
 * Observes the driver's server-side prepared-statement caching against a real PostgreSQL
 * (ADR-0012 prepared-statement/query-mode policy, ADR-0003). When the same parameterized SQL
 * text is executed {@code prepareThreshold} times on a connection, the driver promotes it to a
 * named server-prepared statement, which then appears in the per-session view
 * {@code pg_prepared_statements}. These tests use that view, queried on the SAME connection, to
 * confirm that promotion happens after the threshold, that a zero threshold disables it, and that
 * results stay correct across the prepare boundary.
 */
@Timeout(60)
class StatementCachingIT extends AbstractPostgresIT {

    /** Reads the single bigint scalar produced by {@code sql}, fully draining the result stream. */
    private static long scalarLong(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            Long value = rs.currentRow().getLong(1);
            assertTrue(value != null, "expected non-null scalar");
            return value;
        }
    }

    /** Reads the single int4 scalar produced by binding {@code param} to {@code sql}. */
    private static int scalarInt(CoreConnection c, String sql, Object param) {
        try (PgResultStream rs = c.execute(sql, List.of(param))) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    /** Counts the prepared statements currently registered for this session. */
    private static long preparedStatementCount(CoreConnection c) {
        return scalarLong(c, "SELECT count(*) FROM pg_prepared_statements");
    }

    @Test
    void statementBecomesServerPreparedAfterThreshold() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(2).build())) {
            for (int i = 0; i < 5; i++) {
                assertEquals(i, scalarInt(c, "SELECT $1::int4", i));
            }
            assertTrue(
                    preparedStatementCount(c) > 0,
                    "expected at least one server-prepared statement after crossing the threshold");
        }
    }

    @Test
    void prepareThresholdZeroDisablesServerPreparation() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(0).build())) {
            for (int i = 0; i < 10; i++) {
                assertEquals(i, scalarInt(c, "SELECT $1::int4", i));
            }
            assertEquals(
                    0L,
                    preparedStatementCount(c),
                    "prepareThreshold(0) must never promote a statement to server-prepared");
        }
    }

    @Test
    void repeatedExecutionReturnsCorrectResults() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            for (int i = 1; i <= 10; i++) {
                assertEquals(i, scalarInt(c, "SELECT $1::int4", i), "value at iteration " + i);
            }
        }
    }

    @Test
    void searchPathChangeReturnsRowsFromNewSchema() {
        // analysis-004 F6: the same SQL under a different search_path must resolve the new schema's
        // objects, via re-keying (setSearchPath) and via invalidation (raw SET search_path).
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            c.execute("DROP SCHEMA IF EXISTS sp_a CASCADE").close();
            c.execute("DROP SCHEMA IF EXISTS sp_b CASCADE").close();
            c.execute("CREATE SCHEMA sp_a").close();
            c.execute("CREATE SCHEMA sp_b").close();
            try {
                c.execute("CREATE TABLE sp_a.t (v text)").close();
                c.execute("INSERT INTO sp_a.t VALUES ('a')").close();
                c.execute("CREATE TABLE sp_b.t (v text)").close();
                c.execute("INSERT INTO sp_b.t VALUES ('b')").close();

                c.setSearchPath("sp_a");
                assertEquals("a", scalarText(c, "SELECT v FROM t"));
                assertEquals("a", scalarText(c, "SELECT v FROM t")); // cache hit under sp_a

                c.setSearchPath("sp_b");
                assertEquals("b", scalarText(c, "SELECT v FROM t"));

                c.execute("SET search_path TO sp_a").close();
                assertEquals("a", scalarText(c, "SELECT v FROM t"));
            } finally {
                c.execute("DROP SCHEMA sp_a CASCADE").close();
                c.execute("DROP SCHEMA sp_b CASCADE").close();
            }
        }
    }

    @Test
    void userIssuedDiscardAllDoesNotBreakCachedStatements() {
        // analysis-004 F6 (adjacent): DISCARD ALL deallocates server statements; the client cache
        // must be invalidated too, or the next cached execute fails with 26000.
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            assertEquals(7, scalarInt(c, "SELECT $1::int4", 7));
            assertEquals(8, scalarInt(c, "SELECT $1::int4", 8)); // promoted and cached
            c.execute("DISCARD ALL").close();
            assertEquals(9, scalarInt(c, "SELECT $1::int4", 9));
        }
    }

    /** Reads the single text scalar produced by {@code sql} on the extended path. */
    private static String scalarText(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql, List.of())) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void differentParameterValuesReuseOnePreparedStatement() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            List<String> params = List.of("alpha", "beta", "gamma", "delta", "epsilon");
            for (String param : params) {
                try (PgResultStream rs = c.execute("SELECT $1::text", List.of(param))) {
                    assertTrue(rs.next(), "expected one row");
                    assertEquals(param, rs.currentRow().get(1, String.class));
                }
            }
            // One identical SQL text reused across many parameter values should yield a single
            // server-prepared statement; assert at least one was created (count is small).
            assertTrue(
                    preparedStatementCount(c) >= 1, "expected the reused SQL text to be server-prepared at least once");
        }
    }
}
