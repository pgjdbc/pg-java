package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises query cancellation and timeouts against a real PostgreSQL (ADR-0003 / ADR-0004).
 *
 * <p>{@code CoreConnection.cancel()} sends a cancel request out-of-band (safe from another thread
 * while the connection is blocked in a query); the cancelled query then fails on its result stream
 * with SQLSTATE 57014 ("query canceled"). The server reports cancellation as an ordinary
 * {@code ErrorResponse}, so it surfaces as a plain {@link PgException} carrying 57014 -- not
 * {@code PgTimeoutException}, which is reserved for socket-level timeouts. The error surfaces while
 * <em>consuming</em> the stream; the stream then drains to {@code ReadyForQuery}, leaving the
 * connection reusable ({@code PullResultStream.failAndDrain}).
 *
 * <p>The client-side {@code queryTimeout} timer is armed before the request is sent (analysis-004
 * F8), so a statement that produces no output until it finishes -- a bare {@code pg_sleep}, the
 * primary timeout case -- is cancelled while blocked in {@code prime()}, on both the simple and
 * extended protocol paths. The server-side {@code statement_timeout} is the separate server
 * mechanism, also covered here.
 *
 * <p>These tests are timing-sensitive and use generous margins so a loaded CI host does not flake.
 */
@Timeout(120)
class CancellationTimeoutIT extends AbstractPostgresIT {

    /** Runs {@code sql} and fully consumes the result stream so any cancel/timeout error surfaces. */
    private static void consume(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            while (rs.next()) {
                // drain rows; the cancel/timeout error is thrown from next()
            }
        }
    }

    @Test
    void serverStatementTimeoutAbortsLongQuery() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("SET statement_timeout = '500ms'").close();
            // The server cancels the overrunning statement and reports SQLSTATE 57014.
            PgException error = assertThrows(PgException.class, () -> consume(c, "SELECT pg_sleep(30)"));
            assertEquals("57014", error.sqlState(), "statement_timeout cancels the query (57014)");
        }
    }

    @Test
    void connectionUsableAfterTimeout() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("SET statement_timeout = '500ms'").close();
            assertThrows(PgException.class, () -> consume(c, "SELECT pg_sleep(30)"));

            // A timed-out statement is an ordinary server error: the stream drains to ReadyForQuery
            // and the connection stays reusable rather than being marked broken.
            c.execute("SET statement_timeout = 0").close();
            try (PgResultStream rs = c.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void cancelStopsInFlightQuery() throws InterruptedException {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // Start the canceller before the blocking query so the cancel arrives mid-flight.
            Thread canceller = new Thread(
                    () -> {
                        try {
                            Thread.sleep(500);
                            c.cancel();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } catch (RuntimeException ignored) {
                            // a cancel that races a completed query is harmless
                        }
                    },
                    "cancel-in-flight");
            canceller.start();

            // Without the cancel this would block for 30s; the out-of-band cancel makes the query
            // error out with SQLSTATE 57014 well before then.
            PgException error = assertThrows(PgException.class, () -> consume(c, "SELECT pg_sleep(30)"));
            canceller.join();
            assertEquals("57014", error.sqlState(), "expected query-canceled SQLSTATE");
        }
    }

    @Test
    void clientQueryTimeoutCancelsQueryBlockedInPrime() {
        // analysis-004 F8: a bare pg_sleep produces no row until it finishes, so the query blocks
        // before its first row (simple protocol: in next(); extended: in prime(), since responses
        // are flushed only at Sync). The timer -- armed before the request is sent -- cancels it.
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().queryTimeout(Duration.ofMillis(500)).build())) {
            PgException error = assertThrows(PgException.class, () -> consume(c, "SELECT pg_sleep(30)"));
            assertEquals("57014", error.sqlState(), "client queryTimeout cancels a query blocked before first flush");

            // The connection stays reusable after the cancelled query.
            try (PgResultStream rs = c.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void clientQueryTimeoutCancelsExtendedQueryBlockedInPrime() {
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().queryTimeout(Duration.ofMillis(500)).build())) {
            PgException error = assertThrows(PgException.class, () -> {
                try (PgResultStream rs = c.execute("SELECT pg_sleep(30)", java.util.List.of())) {
                    while (rs.next()) {
                        // drain; the cancel error is thrown while consuming
                    }
                }
            });
            assertEquals("57014", error.sqlState(), "client queryTimeout covers the extended path too");
        }
    }

    @Test
    void shortQueryUnderClientTimeoutSucceeds() {
        try (CoreConnection c = PgConnections.connect(
                connectionConfig().queryTimeout(Duration.ofSeconds(30)).build())) {
            // A brief sleep well under the 30s client timeout must not trip the timer.
            consume(c, "SELECT pg_sleep(0.1)");
            try (PgResultStream rs = c.execute("SELECT 42")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(42, rs.currentRow().getInt(1));
            }
        }
    }
}
