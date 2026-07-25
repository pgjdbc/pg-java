package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.Row;

/**
 * Exercises fetch-size / cursor streaming correctness against a real PostgreSQL: a positive
 * fetch size drives the pull-based, batch-at-a-time portal protocol while a zero fetch size
 * pulls the whole result at once, and either way the row count, ordering, and post-stream
 * connection reuse must hold (the pull-first streaming model of ADR-0005, run on the
 * Testcontainers harness of ADR-0003).
 *
 * <p>A single connection is shared across the streaming cases; the configured-default case
 * opens its own connection so it can set a non-default {@code defaultFetchSize}.
 */
@Timeout(60)
class CursorFetchIT extends AbstractPostgresIT {

    /** Parameterized series query; {@code $1} is the upper bound, ordered ascending. */
    private static final String SERIES = "SELECT i FROM generate_series(1, $1) AS i ORDER BY i";

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    /** Reads the single int produced by {@code sql} on {@code conn}, requiring exactly one row. */
    private static int selectInt(CoreConnection conn, String sql) {
        try (PgResultStream rs = conn.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            Integer value = rs.currentRow().getInt(1);
            assertTrue(value != null, "expected a non-null int");
            return value;
        }
    }

    @Test
    void smallFetchSizeStreamsAllRows() {
        long count = 0;
        long sum = 0;
        try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(1000), 50)) {
            while (rs.next()) {
                Row row = rs.currentRow();
                sum += row.getInt(1);
                count++;
            }
        }
        assertEquals(1000, count, "every row across all batches must surface");
        assertEquals(500500, sum, "sum of 1..1000");
    }

    @Test
    void fetchSizeLargerThanResult() {
        try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(10), 100)) {
            assertEquals(10, rs.count(), "a fetch size above the result size still returns every row");
        }
    }

    @Test
    void fetchSizeOfOne() {
        List<Integer> values;
        try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(5), 1)) {
            values = rs.map(row -> row.getInt(1));
        }
        assertEquals(List.of(1, 2, 3, 4, 5), values, "one-row batches must preserve order");
    }

    @Test
    void zeroFetchSizeReturnsWholeResult() {
        try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(100), 0)) {
            assertEquals(100, rs.count(), "fetch size 0 pulls the entire result at once");
        }
    }

    @Test
    void defaultFetchSizeConfigStreams() {
        try (CoreConnection scoped =
                PgConnections.connect(connectionConfig().defaultFetchSize(25).build())) {
            try (PgResultStream rs = scoped.execute(SERIES, List.<Object>of(200))) {
                assertEquals(200, rs.count(), "the 2-arg execute must stream using the configured default fetch size");
            }
        }
    }

    @Test
    void earlyCloseStopsStreaming() {
        try (PgResultStream rs = connection.execute(SERIES, List.<Object>of(1000), 10)) {
            assertTrue(rs.next(), "row 1");
            assertTrue(rs.next(), "row 2");
            assertTrue(rs.next(), "row 3");
        }
        // The partially-consumed portal must be cleaned up so the connection is reusable.
        assertEquals(1, selectInt(connection, "SELECT 1"), "connection must be reusable after an early close");
    }
}
