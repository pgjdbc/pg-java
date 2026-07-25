package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Decodes the temporal and uuid array families (date[], time[], timestamp[], timestamptz[], uuid[])
 * against a real PostgreSQL, covering empty arrays, NULL elements, and timezone-stable
 * timestamptz[] (ADR-0011, ADR-0003).
 *
 * <p>Arrays decode to {@link java.util.List} of {@code Object}; temporal elements decode to the
 * {@code java.time} types (date[] -&gt; {@link LocalDate}, time[] -&gt; {@link LocalTime},
 * timestamp[] -&gt; {@link LocalDateTime}, timestamptz[] -&gt; {@link OffsetDateTime}) and uuid[] to
 * {@link java.util.UUID}. These tests are decode-only via literal SQL: arrays are not parameter-bound,
 * the server's array text format is parsed into the nested {@code List} shape and read back with
 * {@code getObject(1)}. The session TimeZone is pinned to UTC for deterministic timestamptz.
 */
@Timeout(60)
class TemporalUuidArrayIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
        connection.execute("SET TimeZone TO 'UTC'").close();
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    private static List<?> selectArray(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return (List<?>) rs.currentRow().getObject(1);
        }
    }

    @Test
    void dateArrayDecodes() {
        List<?> arr = selectArray("SELECT '{2021-01-01,2021-12-31}'::date[]");
        assertEquals(2, arr.size());
        assertTrue(arr.get(0).equals(LocalDate.of(2021, 1, 1)));
    }

    @Test
    void timeArrayDecodes() {
        List<?> arr = selectArray("SELECT '{01:02:03,23:59:59}'::time[]");
        assertEquals(LocalTime.of(1, 2, 3), arr.get(0));
    }

    @Test
    void timestampArrayDecodes() {
        List<?> arr = selectArray("SELECT '{2021-01-01 12:00:00, 2021-06-15 08:30:00}'::timestamp[]");
        assertEquals(LocalDateTime.of(2021, 1, 1, 12, 0, 0), arr.get(0));
    }

    @Test
    void uuidArrayDecodes() {
        List<?> arr = selectArray("SELECT ARRAY['123e4567-e89b-12d3-a456-426614174000'::uuid, "
                + "'00000000-0000-0000-0000-000000000000'::uuid]");
        assertEquals(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), arr.get(0));
    }

    @Test
    void emptyTemporalArray() {
        assertTrue(selectArray("SELECT '{}'::date[]").isEmpty());
    }

    @Test
    void arrayWithNullTemporalElement() {
        List<?> arr = selectArray("SELECT '{2021-01-01,NULL}'::date[]");
        assertEquals(2, arr.size());
        assertNull(arr.get(1));
    }

    @Test
    void timestamptzArrayDecodes() {
        List<?> arr = selectArray("SELECT ARRAY['2021-01-01 00:00:00+00'::timestamptz]");
        assertEquals(1, arr.size());
        OffsetDateTime actual = (OffsetDateTime) arr.get(0);
        assertEquals(OffsetDateTime.of(2021, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant(), actual.toInstant());
    }
}
