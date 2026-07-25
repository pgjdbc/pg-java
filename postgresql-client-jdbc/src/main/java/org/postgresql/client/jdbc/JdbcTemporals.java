package org.postgresql.client.jdbc;

import java.sql.Date;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.chrono.IsoEra;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.SignStyle;
import java.time.temporal.ChronoField;
import java.util.Calendar;
import org.postgresql.client.core.Row;

/**
 * Temporal conversions between the core's natural {@code java.time} column values and the JDBC
 * {@code java.sql.Date}/{@code Time}/{@code Timestamp} surface, shared by the result-set getters
 * and the Calendar-parameterized setters.
 *
 * <p>The text form is a lazy fallback (only decoded if the codec ever yields a non-{@code
 * java.time} value), so the common path decodes the column exactly once via {@code getObject}
 * instead of also allocating a String.
 */
final class JdbcTemporals {

    private JdbcTemporals() {}

    /** The calendar's time zone, or the JVM default when no calendar is given. */
    static ZoneId zoneOf(Calendar cal) {
        return cal == null ? ZoneId.systemDefault() : cal.getTimeZone().toZoneId();
    }

    /** PostgreSQL ISO date, unsigned proleptic year of 4-10 digits; BC is a trailing " BC" marker. */
    private static final DateTimeFormatter PG_LOCAL_DATE = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4, 10, SignStyle.NEVER)
            .appendLiteral('-')
            .appendValue(ChronoField.MONTH_OF_YEAR, 2)
            .appendLiteral('-')
            .appendValue(ChronoField.DAY_OF_MONTH, 2)
            .toFormatter();

    static Date toDate(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        LocalDate date =
                switch (value) {
                    case LocalDate d -> d;
                    case LocalDateTime dt -> dt.toLocalDate();
                    case OffsetDateTime dt -> dt.toLocalDate();
                    default -> parsePgDate(row.getString(col));
                };
        return Date.valueOf(date);
    }

    /**
     * Parses the date portion of a PostgreSQL ISO date/timestamp text (the fallback used only when the
     * codec yields a non-{@code java.time} value). Honors wide years (5+ digit years, which the old
     * fixed 10-char substring truncated) and a trailing " BC" era marker (which it silently dropped,
     * turning a BC date into AD) -- A7-F9.
     */
    static LocalDate parsePgDate(String raw) {
        String t = raw.trim();
        boolean bc = t.endsWith(" BC");
        if (bc) {
            t = t.substring(0, t.length() - 3).trim();
        }
        int space = t.indexOf(' '); // strip any time-of-day portion of a timestamp text
        LocalDate date = LocalDate.parse(space < 0 ? t : t.substring(0, space), PG_LOCAL_DATE);
        return bc ? date.with(ChronoField.ERA, IsoEra.BCE.getValue()) : date;
    }

    static Time toTime(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        LocalTime time =
                switch (value) {
                    case LocalTime t -> t;
                    case OffsetTime t -> t.toLocalTime();
                    case LocalDateTime dt -> dt.toLocalTime();
                    case OffsetDateTime dt -> dt.toLocalTime();
                    default -> LocalTime.parse(row.getString(col).trim());
                };
        return Time.valueOf(time);
    }

    static Timestamp toTimestamp(Row row, int col) {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        return switch (value) {
            case LocalDateTime dt -> Timestamp.valueOf(dt);
            case OffsetDateTime dt -> Timestamp.from(dt.toInstant());
            case LocalDate d -> Timestamp.valueOf(d.atStartOfDay());
            case java.time.Instant i -> Timestamp.from(i);
            default -> Timestamp.valueOf(row.getString(col).trim());
        };
    }

    // -- Zone-aware forms. The zone interprets a value with no zone of its own (timestamp/date/time
    // WITHOUT time zone); an absolute value (timestamptz) is projected into that zone (A12-M14). --

    static Date toDate(Row row, int col, ZoneId zone) throws SQLException {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        // A date/timestamp carries a wall-clock date directly; a timestamptz's date is the one seen
        // in the target zone. The java.sql.Date is that date at midnight in the target zone.
        LocalDate date =
                switch (value) {
                    case LocalDate d -> d;
                    case LocalDateTime dt -> dt.toLocalDate();
                    case OffsetDateTime dt -> dt.atZoneSameInstant(zone).toLocalDate();
                    default -> parsePgDate(row.getString(col));
                };
        return new Date(date.atStartOfDay(zone).toInstant().toEpochMilli());
    }

    static Time toTime(Row row, int col, ZoneId zone) throws SQLException {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        LocalTime time =
                switch (value) {
                    case LocalTime t -> t;
                    case OffsetTime t -> t.toLocalTime();
                    case LocalDateTime dt -> dt.toLocalTime();
                    case OffsetDateTime dt -> dt.atZoneSameInstant(zone).toLocalTime();
                    default -> LocalTime.parse(row.getString(col).trim());
                };
        return new Time(time.atDate(LocalDate.EPOCH).atZone(zone).toInstant().toEpochMilli());
    }

    static Timestamp toTimestamp(Row row, int col, ZoneId zone) throws SQLException {
        Object value = row.getObject(col);
        if (value == null) {
            return null;
        }
        // A value with no zone (LocalDateTime/LocalDate) is interpreted in the target zone; an
        // absolute value (OffsetDateTime/Instant) already fixes the instant, so the zone is ignored.
        return switch (value) {
            case LocalDateTime dt -> Timestamp.from(dt.atZone(zone).toInstant());
            case OffsetDateTime dt -> Timestamp.from(dt.toInstant());
            case LocalDate d -> Timestamp.from(d.atStartOfDay(zone).toInstant());
            case java.time.Instant i -> Timestamp.from(i);
            default ->
                Timestamp.from(LocalDateTime.parse(row.getString(col).trim().replace(' ', 'T'))
                        .atZone(zone)
                        .toInstant());
        };
    }
}
