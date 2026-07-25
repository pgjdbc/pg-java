package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises PostgreSQL date/time SQL functions and arithmetic through a real server: field
 * extraction, truncation, date/interval arithmetic, age(), to_char() formatting, AT TIME ZONE,
 * and constructor functions (ADR-0011, ADR-0003).
 *
 * <p>The session pins {@code TimeZone=UTC} so timestamptz rendering is deterministic; the driver
 * already forces {@code DateStyle=ISO} and {@code IntervalStyle=iso_8601}. Type round-trips for the
 * date/time family live in {@code DateTimeTypesIT}; this class focuses on functions.
 */
@Timeout(60)
class DateTimeFunctionsIT extends AbstractPostgresIT {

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

    private static <T> T selectAs(String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    private static double selectDouble(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getDouble(1);
        }
    }

    private static int selectInt(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    private static String selectString(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void extractFields() {
        assertEquals(2021.0, selectDouble("SELECT extract(year FROM DATE '2021-03-14')"), 0.0);
        assertEquals(3.0, selectDouble("SELECT extract(month FROM DATE '2021-03-14')"), 0.0);
        // 2021-03-14 is a Sunday, and PostgreSQL numbers Sunday as 0 for dow.
        assertEquals(0.0, selectDouble("SELECT extract(dow FROM DATE '2021-03-14')"), 0.0);
    }

    @Test
    void dateTrunc() {
        assertEquals(
                LocalDateTime.of(2021, 3, 1, 0, 0, 0),
                selectAs("SELECT date_trunc('month', TIMESTAMP '2021-03-14 10:11:12')", LocalDateTime.class));
    }

    @Test
    void dateArithmetic() {
        // date + int adds days.
        assertEquals(LocalDate.of(2021, 2, 1), selectAs("SELECT DATE '2021-01-01' + 31", LocalDate.class));
        // date - date yields an int day count.
        assertEquals(31, selectInt("SELECT DATE '2021-02-01' - DATE '2021-01-01'"));
    }

    @Test
    void datePlusInterval() {
        assertEquals(
                LocalDateTime.of(2021, 1, 2, 2, 0, 0),
                selectAs("SELECT TIMESTAMP '2021-01-01 00:00:00' + INTERVAL '1 day 2 hours'", LocalDateTime.class));
    }

    @Test
    void ageFunction() {
        // IntervalStyle=iso_8601 is forced, so two months renders as the ISO-8601 literal "P2M".
        assertEquals("P2M", selectString("SELECT age(TIMESTAMP '2021-03-01', TIMESTAMP '2021-01-01')"));
    }

    @Test
    void toCharFormatting() {
        assertEquals("2021-03-14", selectString("SELECT to_char(DATE '2021-03-14', 'YYYY-MM-DD')"));
        assertEquals("09:05", selectString("SELECT to_char(TIMESTAMP '2021-03-14 09:05:00', 'HH24:MI')"));
    }

    @Test
    void atTimeZone() {
        // TIMESTAMP AT TIME ZONE 'UTC' produces a timestamptz at the same instant.
        OffsetDateTime decoded =
                selectAs("SELECT (TIMESTAMP '2021-01-01 12:00:00' AT TIME ZONE 'UTC')", OffsetDateTime.class);
        assertEquals(OffsetDateTime.of(2021, 1, 1, 12, 0, 0, 0, ZoneOffset.UTC).toInstant(), decoded.toInstant());
    }

    @Test
    void makeDateAndInterval() {
        assumeServerAtLeast("make_date", 9, 4);
        assertEquals(LocalDate.of(2021, 6, 15), selectAs("SELECT make_date(2021, 6, 15)", LocalDate.class));
    }
}
