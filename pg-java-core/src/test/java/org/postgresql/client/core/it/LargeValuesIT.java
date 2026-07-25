package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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

/**
 * Exercises large values and TOAST against a real PostgreSQL: payloads big enough that the
 * server stores them out-of-line in a TOAST table, plus wide result rows. These stress the
 * driver's value buffering and result decoding under multi-megabyte transfers, the memory and
 * buffer-management concerns of ADR-0008, over a real container (ADR-0003).
 *
 * <p>The default connection config is unlimited (see {@code SizeLimits}), so no message or
 * single-value cap rejects these payloads; they flow end to end. Payloads are built in Java
 * (ASCII letters / byte patterns) or generated server-side via {@code repeat()}/
 * {@code generate_series()} to keep the source pure ASCII.
 */
@Timeout(120)
class LargeValuesIT extends AbstractPostgresIT {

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

    @Test
    void largeTextRoundTrips() {
        String big = "a".repeat(1_000_000);
        try (PgResultStream rs = connection.execute("SELECT $1::text", List.<Object>of(big))) {
            assertTrue(rs.next(), "expected one row");
            String result = rs.currentRow().getString(1);
            assertEquals(1_000_000, result.length());
            assertEquals(big, result);
        }
    }

    @Test
    void largeTextThroughToastTable() {
        String big = "a".repeat(1_000_000);
        connection
                .execute("CREATE TEMP TABLE large_text_toast (id int, body text)")
                .close();
        connection
                .execute("INSERT INTO large_text_toast (id, body) VALUES (1, $1)", List.<Object>of(big))
                .close();
        try (PgResultStream rs = connection.execute("SELECT body FROM large_text_toast WHERE id = 1")) {
            assertTrue(rs.next(), "expected one row");
            String result = rs.currentRow().getString(1);
            assertEquals(1_000_000, result.length());
            assertEquals(big, result);
        }
    }

    @Test
    void largeByteaRoundTrips() {
        byte[] big = new byte[500_000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 256);
        }
        try (PgResultStream rs = connection.execute("SELECT $1::bytea", List.<Object>of(big))) {
            assertTrue(rs.next(), "expected one row");
            // get(.., byte[].class) decodes via the bytea codec; getBytes() returns the raw
            // column text (the "\x..." hex), so use the codec path for a decoded round trip.
            assertArrayEquals(big, rs.currentRow().get(1, byte[].class));
        }
    }

    @Test
    void largeArrayDecodes() {
        try (PgResultStream rs = connection.execute("SELECT array_agg(g) FROM generate_series(1, 10000) g")) {
            assertTrue(rs.next(), "expected one row");
            List<?> values = (List<?>) rs.currentRow().getObject(1);
            assertEquals(10000, values.size());
            assertEquals(1, values.get(0));
            assertEquals(10000, values.get(9999));
        }
    }

    @Test
    void manyColumnsRow() {
        int columns = 100;
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < columns; i++) {
            if (i > 0) {
                sql.append(',');
            }
            sql.append(i);
        }
        try (PgResultStream rs = connection.execute(sql.toString())) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(columns, rs.metadata().columnCount());
            assertEquals(0, rs.currentRow().getInt(1));
            assertEquals(99, rs.currentRow().getInt(100));
        }
    }

    @Test
    void longTextLengthOnServer() {
        try (PgResultStream rs = connection.execute("SELECT length(repeat('z', 200000))")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(200000, rs.currentRow().getInt(1));
        }
    }
}
