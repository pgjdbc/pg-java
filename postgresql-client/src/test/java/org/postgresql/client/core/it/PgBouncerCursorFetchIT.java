package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Confirms that the driver's fetch-size portal resumption works through a real PgBouncer in
 * transaction-pooling mode (ADR-0013, {@code docs/pooler-compatibility.md}) when the streaming
 * fetch happens inside an explicit open transaction.
 *
 * <p>In transaction pooling each transaction may land on a different backend session, so a
 * fetch-size stream that spans multiple portal round trips is only well defined while a single
 * transaction stays open and pins the work to one backend. As the compatibility doc states, the
 * driver's fetch-size portal resumption requires the transaction to stay open on the same
 * session. Every test below therefore wraps its streaming fetch in {@code begin()}/{@code
 * commit()}; the unsupported autocommit-streaming case is deliberately not exercised because it
 * would be nondeterministic through the pooler.
 *
 * <p>These tests assert only row counts and values, never backend PID behavior.
 */
@Timeout(120)
class PgBouncerCursorFetchIT extends AbstractPgBouncerIT {

    /** Parameterized series query; {@code $1} is the upper bound, ordered ascending. */
    private static final String SERIES = "SELECT i FROM generate_series(1, $1::int) AS i ORDER BY i";

    @Test
    void fetchSizeStreamingInsideTransaction() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();
            long count = 0;
            try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(1000), 50)) {
                while (rs.next()) {
                    // The transaction is open, so successive portal fetches resume on the same
                    // pinned backend and the values stay sequential 1..1000.
                    count++;
                    assertEquals(count, (long) rs.currentRow().getInt(1), "rows stream in order across portal fetches");
                }
            }
            assertEquals(1000, count, "every row across all portal fetches must surface");
            connection.commit();
        }
    }

    @Test
    void fetchSizeOfOneInsideTransaction() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();
            long count = 0;
            try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(5), 1)) {
                while (rs.next()) {
                    count++;
                }
            }
            assertEquals(5, count, "a one-row fetch size forces maximum portal round trips but loses no rows");
            connection.commit();
        }
    }

    @Test
    void fetchSizeLargerThanResultInsideTransaction() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().poolerCompatible().build())) {
            connection.begin();
            long count = 0;
            try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(10), 100)) {
                while (rs.next()) {
                    count++;
                }
            }
            assertEquals(10, count, "a fetch size above the result size returns every row in a single underflow fetch");
            connection.commit();
        }
    }
}
