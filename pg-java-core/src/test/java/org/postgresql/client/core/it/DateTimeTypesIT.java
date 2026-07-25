package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.Collections;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgInterval;
import org.postgresql.client.core.PgResultStream;

/**
 * Round-trips the date/time family (date, time, timetz, timestamp, timestamptz, interval)
 * through a real PostgreSQL, covering microsecond precision, offsets, the infinity sentinels,
 * and SQL NULL (ADR-0011, ADR-0003).
 *
 * <p>The session pins {@code TimeZone=UTC} so timestamptz rendering is deterministic; the
 * driver already forces {@code DateStyle=ISO} and {@code IntervalStyle=iso_8601}.
 */
@Timeout(60)
class DateTimeTypesIT extends AbstractPostgresIT {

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

    private static <T> T roundTrip(String pgType, Object value, Class<T> type) {
        try (PgResultStream rs = connection.execute("SELECT $1::" + pgType, Collections.singletonList(value))) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    private static <T> T selectAs(String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    @Test
    void dateRoundTripsAndInfinity() {
        assertEquals(LocalDate.of(2021, 3, 14), roundTrip("date", LocalDate.of(2021, 3, 14), LocalDate.class));
        assertEquals(LocalDate.of(1, 1, 1), roundTrip("date", LocalDate.of(1, 1, 1), LocalDate.class));
        assertEquals(LocalDate.MAX, selectAs("SELECT 'infinity'::date", LocalDate.class));
        assertEquals(LocalDate.MIN, selectAs("SELECT '-infinity'::date", LocalDate.class));
    }

    @Test
    void timeRoundTripsWithMicroseconds() {
        // PostgreSQL time resolution is microseconds, so the nanos are a multiple of 1000.
        LocalTime value = LocalTime.of(13, 14, 15, 123_456_000);
        assertEquals(value, roundTrip("time", value, LocalTime.class));
        assertEquals(LocalTime.MIDNIGHT, roundTrip("time", LocalTime.MIDNIGHT, LocalTime.class));
    }

    @Test
    void timeTzCarriesItsOffset() {
        OffsetTime value = OffsetTime.of(LocalTime.of(12, 34, 56), ZoneOffset.ofHoursMinutes(5, 30));
        assertEquals(value, selectAs("SELECT '12:34:56+05:30'::timetz", OffsetTime.class));
    }

    @Test
    void timestampRoundTripsWithMicroseconds() {
        LocalDateTime value = LocalDateTime.of(2021, 3, 14, 13, 14, 15, 654_321_000);
        assertEquals(value, roundTrip("timestamp", value, LocalDateTime.class));
    }

    @Test
    void timestampTzRoundTripsToTheSameInstant() {
        OffsetDateTime value = OffsetDateTime.of(LocalDateTime.of(2021, 3, 14, 9, 0, 0), ZoneOffset.ofHours(-4));
        OffsetDateTime decoded = roundTrip("timestamptz", value, OffsetDateTime.class);
        // The server re-renders in UTC, so the offset differs but the instant must match.
        assertEquals(value.toInstant(), decoded.toInstant());
    }

    @Test
    void intervalDecodes() {
        // Decode-only: parameter-binding a PgInterval is not yet supported by the codec layer.
        assertEquals(
                new PgInterval(1, 2, 3, 4, 5, 6, 0),
                selectAs("SELECT '1 year 2 mons 3 days 04:05:06'::interval", PgInterval.class));
        assertEquals(PgInterval.ZERO, selectAs("SELECT '0'::interval", PgInterval.class));
        assertEquals(
                new PgInterval(0, 0, 0, 0, 0, 1, 500_000),
                selectAs("SELECT '1.5 seconds'::interval", PgInterval.class));
    }

    @Test
    void nullTemporalIsNull() {
        assertNull(roundTrip("timestamptz", null, OffsetDateTime.class));
        assertNull(selectAs("SELECT NULL::date", LocalDate.class));
    }
}
