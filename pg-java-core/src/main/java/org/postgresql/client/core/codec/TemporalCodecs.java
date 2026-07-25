package org.postgresql.client.core.codec;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.chrono.IsoEra;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgInterval;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * The built-in temporal codecs (ADR-0011), decoding the server's ISO text format (DateStyle=ISO,
 * IntervalStyle=iso_8601 are forced by default): date, time, timetz, timestamp, timestamptz, and
 * interval. {@code +/-infinity} maps to the {@code java.time} MIN/MAX sentinels. The fixed-width
 * types date, time, timestamp, and timestamptz decode the {@code integer_datetimes} binary form and
 * prefer binary; timetz and interval stay text (offset/composite forms). timestamptz's binary form
 * is an offset-less UTC instant, so its binary decoder renders it in the session zone
 * ({@link CodecContext#sessionZone()}) to reproduce the session-timezone offset of the text form.
 */
final class TemporalCodecs {

    private TemporalCodecs() {}

    /** PostgreSQL's date/timestamp binary epoch: 2000-01-01 00:00:00. */
    private static final LocalDate PG_EPOCH_DATE = LocalDate.of(2000, 1, 1);

    /** The binary form of {@code time '24:00:00'}, one microsecond-tick past LocalTime's range. */
    private static final long MICROS_24_00 = 86_400_000_000L;

    private static final LocalDateTime PG_EPOCH_TIMESTAMP = LocalDateTime.of(2000, 1, 1, 0, 0, 0);

    /** The date/timestamp binary epoch (2000-01-01 00:00:00) as a UTC instant, for timestamptz. */
    private static final Instant PG_EPOCH_INSTANT = PG_EPOCH_TIMESTAMP.toInstant(ZoneOffset.UTC);

    // The date/time/timestamp text forms have a fixed, digit-positional grammar (PostgreSQL always
    // emits ISO yyyy-mm-dd[ hh:mm:ss[.f..]], BC via a trailing " BC", zero-padded fields). Parsing
    // it by hand rather than through DateTimeFormatter avoids that machinery's per-call allocation:
    // a timestamp text decode went from ~1.5 KB/op (a Parsed/field-map/context graph per parse) to
    // the java.time value plus at most a transient StringBuilder for the fraction (N5.7). The
    // scanners validate ranges via LocalDate/LocalTime.of, so malformed input still fails loudly.

    /** Parses a PostgreSQL ISO date, honoring wide years and a trailing " BC" era marker. */
    private static LocalDate parseDate(String text) {
        boolean bc = text.endsWith(" BC");
        String body = bc ? text.substring(0, text.length() - 3) : text;
        LocalDate date = parseDateAt(body, 0, body.length());
        return bc ? date.with(ChronoField.ERA, IsoEra.BCE.getValue()) : date;
    }

    /**
     * Parses a PostgreSQL ISO time. PostgreSQL allows {@code 24:00:00}, which {@code LocalTime}
     * cannot represent; it maps to {@link LocalTime#MAX} (pgjdbc parity) instead of throwing.
     */
    private static LocalTime parseTime(String text) {
        return parseTimeAt(text, 0, text.length());
    }

    /** Parses a PostgreSQL ISO local timestamp body (no timezone), applying the BC era when requested. */
    private static LocalDateTime parseLocalDateTime(String body, boolean bc) {
        int space = body.indexOf(' ');
        if (space < 0) {
            throw malformedTemporal(body);
        }
        LocalDate date = parseDateAt(body, 0, space);
        LocalTime time = parseTimeAt(body, space + 1, body.length());
        LocalDateTime local = LocalDateTime.of(date, time);
        return bc ? local.with(ChronoField.ERA, IsoEra.BCE.getValue()) : local;
    }

    /** Parses {@code yyyy-mm-dd} (unsigned year, 1+ digits) in {@code [start, end)} of {@code s}. */
    private static LocalDate parseDateAt(String s, int start, int end) {
        int firstDash = s.indexOf('-', start);
        if (firstDash < start || firstDash >= end || firstDash == start) {
            throw malformedTemporal(s);
        }
        int year = parseYear(s, start, firstDash);
        int i = firstDash + 1;
        int month = parseTwoDigits(s, i, end);
        expect(s, i + 2, end, '-');
        int day = parseTwoDigits(s, i + 3, end);
        if (i + 5 != end) {
            throw malformedTemporal(s);
        }
        return LocalDate.of(year, month, day);
    }

    /**
     * Parses {@code hh:mm[:ss[.f..]]} in {@code [start, end)}, mapping {@code 24:00[:00]} to
     * {@link LocalTime#MAX}. Seconds are optional because our own wide-year/BC encode renders the
     * time via {@link LocalTime#toString()}, which drops {@code :ss} when it is zero (e.g.
     * {@code 12:00}); PostgreSQL's own output always includes seconds.
     */
    private static LocalTime parseTimeAt(String s, int start, int end) {
        int hour = parseTwoDigits(s, start, end);
        expect(s, start + 2, end, ':');
        int minute = parseTwoDigits(s, start + 3, end);
        int i = start + 5;
        int second = 0;
        int nano = 0;
        if (i < end && s.charAt(i) == ':') {
            second = parseTwoDigits(s, i + 1, end);
            i += 3;
            if (i < end && s.charAt(i) == '.') {
                i++;
                int fracStart = i;
                long frac = 0;
                while (i < end) {
                    int d = s.charAt(i) - '0';
                    if (d < 0 || d > 9) {
                        break;
                    }
                    frac = frac * 10 + d;
                    i++;
                }
                int digits = i - fracStart;
                if (digits < 1 || digits > 9) {
                    throw malformedTemporal(s);
                }
                for (int p = digits; p < 9; p++) {
                    frac *= 10;
                }
                nano = (int) frac;
            }
        }
        if (i != end) {
            throw malformedTemporal(s);
        }
        // PostgreSQL emits 24:00:00 for a time at end-of-day; LocalTime cannot hold hour 24.
        if (hour == 24 && minute == 0 && second == 0 && nano == 0) {
            return LocalTime.MAX;
        }
        return LocalTime.of(hour, minute, second, nano);
    }

    /** Parses the unsigned year in {@code [start, end)}, bounded to the {@link LocalDate} range. */
    private static int parseYear(String s, int start, int end) {
        long year = 0;
        for (int j = start; j < end; j++) {
            int d = s.charAt(j) - '0';
            if (d < 0 || d > 9) {
                throw malformedTemporal(s);
            }
            year = year * 10 + d;
            if (year > 999_999_999L) {
                throw malformedTemporal(s);
            }
        }
        return (int) year;
    }

    /** Parses exactly two digits at {@code i} (which must be within {@code [., end)}). */
    private static int parseTwoDigits(String s, int i, int end) {
        if (i + 2 > end) {
            throw malformedTemporal(s);
        }
        int d0 = s.charAt(i) - '0';
        int d1 = s.charAt(i + 1) - '0';
        if (d0 < 0 || d0 > 9 || d1 < 0 || d1 > 9) {
            throw malformedTemporal(s);
        }
        return d0 * 10 + d1;
    }

    /** Requires {@code s.charAt(i) == c} within {@code [., end)}. */
    private static void expect(String s, int i, int end, char c) {
        if (i >= end || s.charAt(i) != c) {
            throw malformedTemporal(s);
        }
    }

    /** A bounded-message exception for malformed temporal text (the input may be attacker-supplied). */
    private static DateTimeException malformedTemporal(String s) {
        String snippet = s.length() <= 40 ? s : s.substring(0, 40) + "...";
        return new DateTimeException("malformed temporal text: \"" + snippet + "\"");
    }

    /**
     * The date body of a BC (ISO year {@code <= 0}) value as PostgreSQL's unsigned era form
     * ({@code 0044-03-15} for ISO year -43). PostgreSQL rejects ISO-8601's signed/zero years
     * ({@code 0000-01-01}, {@code -0043-03-15}), so era-aware text encode is required for BC
     * values to round-trip (N1.21); ISO proleptic year 0 is 1 BC, -1 is 2 BC, and so on.
     */
    private static StringBuilder bcDateBody(LocalDate value) {
        return dateBody(1 - value.getYear(), value.getMonthValue(), value.getDayOfMonth());
    }

    /** An unsigned {@code yyyy-mm-dd} body: the year zero-padded to at least four digits, no era. */
    private static StringBuilder dateBody(int displayYear, int month, int day) {
        StringBuilder sb = new StringBuilder(13);
        String year = Integer.toString(displayYear);
        for (int pad = 4 - year.length(); pad > 0; pad--) {
            sb.append('0');
        }
        sb.append(year).append('-');
        appendTwoDigits(sb, month).append('-');
        return appendTwoDigits(sb, day);
    }

    private static StringBuilder appendTwoDigits(StringBuilder sb, int value) {
        if (value < 10) {
            sb.append('0');
        }
        return sb.append(value);
    }

    /**
     * Renders a date in PostgreSQL's text-output shape for getString parity across wire formats
     * (N1.21): infinity tokens, unsigned wide years (no ISO {@code +} sign), and the trailing-BC
     * era form -- where {@link LocalDate#toString} would emit signed/zero ISO years.
     */
    private static String renderDate(LocalDate value) {
        if (value.equals(LocalDate.MAX)) {
            return "infinity";
        }
        if (value.equals(LocalDate.MIN)) {
            return "-infinity";
        }
        boolean bc = value.getYear() <= 0;
        StringBuilder sb =
                bc ? bcDateBody(value) : dateBody(value.getYear(), value.getMonthValue(), value.getDayOfMonth());
        return (bc ? sb.append(" BC") : sb).toString();
    }

    /**
     * Renders a time in PostgreSQL's text-output shape: seconds always present and the
     * microsecond fraction with trailing zeros trimmed -- where {@link LocalTime#toString} drops
     * {@code :00} seconds and prints the fraction in three-digit groups.
     */
    private static String renderTime(LocalTime value) {
        if (value.equals(LocalTime.MAX)) {
            // The binary decode maps time '24:00:00' to LocalTime.MAX; render it back.
            return "24:00:00";
        }
        return appendTimeOfDay(new StringBuilder(15), value).toString();
    }

    /**
     * Renders a timestamptz in PostgreSQL's text-output shape: the session-zone offset in
     * PostgreSQL's trimmed form ({@code +02}, {@code +05:30}, {@code -00:25:21}) after the
     * space-separated timestamp body, with the era suffix last. The binary decode already
     * re-zoned the instant into the session zone, so the offset here matches the text form.
     */
    private static String renderTimestampTz(OffsetDateTime value) {
        if (value.equals(OffsetDateTime.MAX)) {
            return "infinity";
        }
        if (value.equals(OffsetDateTime.MIN)) {
            return "-infinity";
        }
        boolean bc = value.getYear() <= 0;
        StringBuilder sb = bc
                ? bcDateBody(value.toLocalDate())
                : dateBody(value.getYear(), value.getMonthValue(), value.getDayOfMonth());
        sb.append(' ');
        appendTimeOfDay(sb, value.toLocalTime());
        appendPgOffset(sb, value.getOffset());
        return (bc ? sb.append(" BC") : sb).toString();
    }

    /** Appends a zone offset the way PostgreSQL prints one: minutes/seconds only when nonzero. */
    private static StringBuilder appendPgOffset(StringBuilder sb, ZoneOffset offset) {
        int total = offset.getTotalSeconds();
        sb.append(total < 0 ? '-' : '+');
        int abs = Math.abs(total);
        appendTwoDigits(sb, abs / 3600);
        int minutes = (abs / 60) % 60;
        int seconds = abs % 60;
        if (minutes != 0 || seconds != 0) {
            appendTwoDigits(sb.append(':'), minutes);
            if (seconds != 0) {
                appendTwoDigits(sb.append(':'), seconds);
            }
        }
        return sb;
    }

    /** Renders a local timestamp in PostgreSQL's text-output shape (space separator, era BC). */
    private static String renderTimestamp(LocalDateTime value) {
        if (value.equals(LocalDateTime.MAX)) {
            return "infinity";
        }
        if (value.equals(LocalDateTime.MIN)) {
            return "-infinity";
        }
        boolean bc = value.getYear() <= 0;
        StringBuilder sb = bc
                ? bcDateBody(value.toLocalDate())
                : dateBody(value.getYear(), value.getMonthValue(), value.getDayOfMonth());
        sb.append(' ');
        appendTimeOfDay(sb, value.toLocalTime());
        return (bc ? sb.append(" BC") : sb).toString();
    }

    private static StringBuilder appendTimeOfDay(StringBuilder sb, LocalTime value) {
        appendTwoDigits(sb, value.getHour()).append(':');
        appendTwoDigits(sb, value.getMinute()).append(':');
        appendTwoDigits(sb, value.getSecond());
        int micros = value.getNano() / 1_000;
        if (micros > 0) {
            String digits = Integer.toString(1_000_000 + micros).substring(1);
            int end = digits.length();
            while (digits.charAt(end - 1) == '0') {
                end--;
            }
            sb.append('.').append(digits, 0, end);
        }
        return sb;
    }

    static void register(CodecRegistry registry) {
        registry.register(new DateCodec());
        registry.register(new TimeCodec());
        registry.register(new TimeTzCodec());
        registry.register(new TimestampCodec());
        registry.register(new TimestampTzCodec());
        registry.register(new IntervalCodec());
    }

    static final class DateCodec extends AbstractCodec<LocalDate> {
        DateCodec() {
            super(LocalDate.class, Oids.DATE);
        }

        @Override
        protected LocalDate decodeText(String text, CodecContext context) {
            return switch (text) {
                case "infinity" -> LocalDate.MAX;
                case "-infinity" -> LocalDate.MIN;
                default -> parseDate(text);
            };
        }

        @Override
        protected LocalDate decodeBinary(ByteSlice value, CodecContext context) {
            // date binary form is int4 days since 2000-01-01, with MAX/MIN days as +/-infinity.
            int days = binaryInt32(value);
            if (days == Integer.MAX_VALUE) {
                return LocalDate.MAX;
            }
            if (days == Integer.MIN_VALUE) {
                return LocalDate.MIN;
            }
            return PG_EPOCH_DATE.plusDays(days);
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            // getString parity across wire formats (N1.21): a binary column renders in
            // PostgreSQL's text-output shape, not LocalDate.toString()'s ISO form.
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context);
            }
            return renderDate(decodeBinary(value, context));
        }

        @Override
        protected String encodeAsText(LocalDate value, CodecContext context) {
            if (value.equals(LocalDate.MAX)) {
                return "infinity";
            }
            if (value.equals(LocalDate.MIN)) {
                return "-infinity";
            }
            if (value.getYear() <= 0) {
                return bcDateBody(value).append(" BC").toString();
            }
            if (value.getYear() > 9999) {
                // LocalDate.toString() prefixes 5+ digit years with ISO-8601's '+', which
                // PostgreSQL's datetime parser rejects; emit the unsigned wide-year body it
                // accepts, matching the decode-side renderDate (N1.21).
                return dateBody(value.getYear(), value.getMonthValue(), value.getDayOfMonth())
                        .toString();
            }
            return value.toString();
        }
    }

    static final class TimeCodec extends AbstractCodec<LocalTime> {
        TimeCodec() {
            super(LocalTime.class, Oids.TIME);
        }

        @Override
        protected LocalTime decodeText(String text, CodecContext context) {
            return parseTime(text);
        }

        @Override
        protected LocalTime decodeBinary(ByteSlice value, CodecContext context) {
            // time binary form is int8 microseconds since midnight; 24:00:00 maps to MAX.
            long micros = binaryInt64(value);
            return micros == MICROS_24_00 ? LocalTime.MAX : LocalTime.ofNanoOfDay(micros * 1_000L);
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            // getString parity across wire formats (N1.21): seconds always present, micros
            // fraction trimmed, and 24:00:00 rendered back from its LocalTime.MAX mapping.
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context);
            }
            return renderTime(decodeBinary(value, context));
        }
    }

    static final class TimeTzCodec extends AbstractCodec<OffsetTime> {
        TimeTzCodec() {
            super(OffsetTime.class, Oids.TIMETZ);
        }

        @Override
        protected OffsetTime decodeText(String text, CodecContext context) {
            int split = offsetStart(text, 0);
            LocalTime time = parseTime(text.substring(0, split));
            return OffsetTime.of(time, parseOffset(text.substring(split)));
        }
    }

    /**
     * Rounds to PostgreSQL's microsecond resolution, half-up, matching what the server itself does
     * to a finer-grained literal: a bound {@code Instant.now()} with nanosecond precision must read
     * back as the server would have stored its text form. The infinity sentinels pass through
     * (LocalDateTime.MAX would overflow on the carry).
     */
    static LocalDateTime roundToMicros(LocalDateTime value) {
        int rem = value.getNano() % 1_000;
        if (rem == 0 || value.equals(LocalDateTime.MAX) || value.equals(LocalDateTime.MIN)) {
            return value;
        }
        return rem >= 500 ? value.plusNanos(1_000 - rem) : value.minusNanos(rem);
    }

    /** See {@link #roundToMicros(LocalDateTime)}. */
    static OffsetDateTime roundToMicros(OffsetDateTime value) {
        int rem = value.getNano() % 1_000;
        if (rem == 0 || value.equals(OffsetDateTime.MAX) || value.equals(OffsetDateTime.MIN)) {
            return value;
        }
        return rem >= 500 ? value.plusNanos(1_000 - rem) : value.minusNanos(rem);
    }

    static final class TimestampCodec extends AbstractCodec<LocalDateTime> {
        TimestampCodec() {
            super(LocalDateTime.class, Oids.TIMESTAMP);
        }

        @Override
        protected LocalDateTime decodeText(String text, CodecContext context) {
            return switch (text) {
                case "infinity" -> LocalDateTime.MAX;
                case "-infinity" -> LocalDateTime.MIN;
                default -> {
                    boolean bc = text.endsWith(" BC");
                    yield parseLocalDateTime(bc ? text.substring(0, text.length() - 3) : text, bc);
                }
            };
        }

        @Override
        protected LocalDateTime decodeBinary(ByteSlice value, CodecContext context) {
            // timestamp binary form is int8 microseconds since 2000-01-01, with MAX/MIN as +/-infinity.
            long micros = binaryInt64(value);
            if (micros == Long.MAX_VALUE) {
                return LocalDateTime.MAX;
            }
            if (micros == Long.MIN_VALUE) {
                return LocalDateTime.MIN;
            }
            return PG_EPOCH_TIMESTAMP.plus(micros, ChronoUnit.MICROS);
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, LocalDateTime value, CodecContext context) {
            // int8 microseconds since 2000-01-01, the inverse of decodeBinary; MAX/MIN are +/-infinity.
            value = roundToMicros(value);
            long micros = value.equals(LocalDateTime.MAX)
                    ? Long.MAX_VALUE
                    : value.equals(LocalDateTime.MIN)
                            ? Long.MIN_VALUE
                            : ChronoUnit.MICROS.between(PG_EPOCH_TIMESTAMP, value);
            writeBinaryInt64(buf, micros);
        }

        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            // getString parity across wire formats (N1.21): space separator and infinity
            // tokens, not LocalDateTime.toString()'s 'T' form.
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context);
            }
            return renderTimestamp(decodeBinary(value, context));
        }

        @Override
        protected String encodeAsText(LocalDateTime value, CodecContext context) {
            value = roundToMicros(value);
            if (value.equals(LocalDateTime.MAX)) {
                return "infinity";
            }
            if (value.equals(LocalDateTime.MIN)) {
                return "-infinity";
            }
            if (value.getYear() <= 0) {
                // Space separator (not ISO 'T') to match the era form PostgreSQL emits and accepts.
                return bcDateBody(value.toLocalDate())
                        .append(' ')
                        .append(value.toLocalTime())
                        .append(" BC")
                        .toString();
            }
            if (value.getYear() > 9999) {
                // LocalDateTime.toString() prefixes 5+ digit years with ISO-8601's '+', which
                // PostgreSQL's datetime parser rejects; emit the unsigned wide-year form (N1.21).
                return dateBody(value.getYear(), value.getMonthValue(), value.getDayOfMonth())
                        .append(' ')
                        .append(value.toLocalTime())
                        .toString();
            }
            return value.toString();
        }
    }

    static final class TimestampTzCodec extends AbstractCodec<OffsetDateTime> {
        TimestampTzCodec() {
            super(OffsetDateTime.class, Oids.TIMESTAMPTZ);
        }

        @Override
        protected OffsetDateTime decodeText(String text, CodecContext context) {
            return switch (text) {
                case "infinity" -> OffsetDateTime.MAX;
                case "-infinity" -> OffsetDateTime.MIN;
                default -> {
                    boolean bc = text.endsWith(" BC");
                    String body = bc ? text.substring(0, text.length() - 3) : text;
                    int space = body.indexOf(' ');
                    int split = offsetStart(body, space < 0 ? 0 : space);
                    LocalDateTime local = parseLocalDateTime(body.substring(0, split), bc);
                    yield OffsetDateTime.of(local, parseOffset(body.substring(split)));
                }
            };
        }

        @Override
        protected OffsetDateTime decodeBinary(ByteSlice value, CodecContext context) {
            // timestamptz binary form is int8 microseconds since 2000-01-01 UTC (offset-less), with
            // MAX/MIN as +/-infinity. Render in the session zone so the offset matches the text form.
            long micros = binaryInt64(value);
            if (micros == Long.MAX_VALUE) {
                return OffsetDateTime.MAX;
            }
            if (micros == Long.MIN_VALUE) {
                return OffsetDateTime.MIN;
            }
            return OffsetDateTime.ofInstant(PG_EPOCH_INSTANT.plus(micros, ChronoUnit.MICROS), context.sessionZone());
        }

        @Override
        public int preferredFormat() {
            return ProtocolConstants.FORMAT_BINARY;
        }

        @Override
        public boolean prefersBinaryParameter() {
            return true;
        }

        @Override
        public void encodeBinaryTo(PgWriteBuffer buf, OffsetDateTime value, CodecContext context) {
            // int8 microseconds since 2000-01-01 UTC (offset-less), the inverse of decodeBinary;
            // toInstant() collapses the offset so any equal instant encodes identically.
            value = roundToMicros(value);
            long micros = value.equals(OffsetDateTime.MAX)
                    ? Long.MAX_VALUE
                    : value.equals(OffsetDateTime.MIN)
                            ? Long.MIN_VALUE
                            : ChronoUnit.MICROS.between(PG_EPOCH_INSTANT, value.toInstant());
            writeBinaryInt64(buf, micros);
        }

        @Override
        public String textValue(ByteSlice value, int formatCode, CodecContext context) {
            // getString parity across wire formats (N1.21): the session-zone offset in
            // PostgreSQL's trimmed spelling, not OffsetDateTime.toString()'s ISO 'T'/'Z' form.
            if (formatCode == ProtocolConstants.FORMAT_TEXT) {
                return asText(value, context);
            }
            return renderTimestampTz(decodeBinary(value, context));
        }

        @Override
        protected String encodeAsText(OffsetDateTime value, CodecContext context) {
            value = roundToMicros(value);
            if (value.equals(OffsetDateTime.MAX)) {
                return "infinity";
            }
            if (value.equals(OffsetDateTime.MIN)) {
                return "-infinity";
            }
            if (value.getYear() <= 0) {
                // "Z" spelled as an explicit offset: PostgreSQL's parser is surest with
                // "<date> <time><offset> BC", the shape it emits itself.
                String offset = value.getOffset().getId();
                return bcDateBody(value.toLocalDate())
                        .append(' ')
                        .append(value.toLocalTime())
                        .append("Z".equals(offset) ? "+00:00" : offset)
                        .append(" BC")
                        .toString();
            }
            if (value.getYear() > 9999) {
                // OffsetDateTime.toString() prefixes 5+ digit years with ISO-8601's '+', which
                // PostgreSQL's datetime parser rejects; emit the unsigned wide-year form (N1.21).
                String offset = value.getOffset().getId();
                return dateBody(value.getYear(), value.getMonthValue(), value.getDayOfMonth())
                        .append(' ')
                        .append(value.toLocalTime())
                        .append("Z".equals(offset) ? "+00:00" : offset)
                        .toString();
            }
            return value.toString();
        }
    }

    static final class IntervalCodec extends AbstractCodec<PgInterval> {
        IntervalCodec() {
            super(PgInterval.class, Oids.INTERVAL);
        }

        @Override
        protected PgInterval decodeText(String text, CodecContext context) {
            return parseIso8601(text);
        }

        @Override
        protected String encodeAsText(PgInterval value, CodecContext context) {
            return toIso8601(value);
        }

        /**
         * Write-through ISO-8601 encode (N5.7): appends the {@code P..Y..M..DT..H..M..S} form
         * straight into the wire buffer, writing each field as ASCII digits. Replaces the
         * {@link #encodeAsText} path, whose {@code String.format}/{@code replaceAll} in
         * {@link #secondsField} allocated ~1.7 KB per interval. {@code encodeAsText}/{@code toIso8601}
         * stay for {@code getString} and the by-value {@code encodeText}.
         */
        @Override
        public void encodeTextTo(PgWriteBuffer buf, PgInterval value, CodecContext context) {
            buf.writeByte('P');
            writeAsciiDecimal(buf, value.years());
            buf.writeByte('Y');
            writeAsciiDecimal(buf, value.months());
            buf.writeByte('M');
            writeAsciiDecimal(buf, value.days());
            buf.writeByte('D');
            buf.writeByte('T');
            writeAsciiDecimal(buf, value.hours());
            buf.writeByte('H');
            writeAsciiDecimal(buf, value.minutes());
            buf.writeByte('M');
            writeSecondsField(buf, value.seconds(), value.microseconds());
            buf.writeByte('S');
        }
    }

    /** Appends the combined whole-second and microsecond fields, trimming trailing fraction zeros. */
    private static void writeSecondsField(PgWriteBuffer buf, int seconds, int microseconds) {
        if (microseconds == 0) {
            AbstractCodec.writeAsciiDecimal(buf, seconds);
            return;
        }
        long totalMicros = seconds * 1_000_000L + microseconds;
        if (totalMicros < 0) {
            buf.writeByte('-');
            totalMicros = -totalMicros;
        }
        AbstractCodec.writeAsciiDecimal(buf, totalMicros / 1_000_000);
        buf.writeByte('.');
        // Six fraction digits, most-significant first, stopping at the last non-zero digit.
        int frac = (int) (totalMicros % 1_000_000);
        int lastNonZero = 6;
        for (int scale = 100_000, d = 1; d <= 6; d++, scale /= 10) {
            if (frac / scale % 10 != 0) {
                lastNonZero = d;
            }
        }
        for (int scale = 100_000, d = 1; d <= lastNonZero; d++, scale /= 10) {
            buf.writeByte('0' + (frac / scale % 10));
        }
    }

    /**
     * Renders a {@link PgInterval} as an ISO-8601 duration ({@code P..Y..M..DT..H..M..S}).
     * PostgreSQL accepts this form on input under any {@code IntervalStyle}, and it round-trips
     * through {@link #parseIso8601}. Components may be individually negative, matching PostgreSQL's
     * mixed-sign intervals; the seconds field carries the fractional microseconds.
     */
    private static String toIso8601(PgInterval value) {
        StringBuilder sb = new StringBuilder("P");
        sb.append(value.years()).append('Y');
        sb.append(value.months()).append('M');
        sb.append(value.days()).append('D');
        sb.append('T');
        sb.append(value.hours()).append('H');
        sb.append(value.minutes()).append('M');
        sb.append(secondsField(value.seconds(), value.microseconds())).append('S');
        return sb.toString();
    }

    /** Formats the combined whole-second and microsecond fields, trimming trailing fraction zeros. */
    private static String secondsField(int seconds, int microseconds) {
        if (microseconds == 0) {
            return Integer.toString(seconds);
        }
        long totalMicros = seconds * 1_000_000L + microseconds;
        boolean negative = totalMicros < 0;
        long abs = Math.abs(totalMicros);
        String fraction = String.format("%06d", abs % 1_000_000).replaceAll("0+$", "");
        return (negative ? "-" : "") + (abs / 1_000_000) + "." + fraction;
    }

    /** Finds the index where the timezone offset begins (a '+'/'-'/'Z' after {@code from}). */
    private static int offsetStart(String text, int from) {
        for (int i = Math.max(from, 1); i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '+' || c == '-' || c == 'Z' || c == 'z') {
                return i;
            }
        }
        throw new PgException("missing timezone offset in value: " + text);
    }

    /** Parses a PostgreSQL offset: {@code Z}, {@code +HH}, {@code +HHmm}, {@code +HH:mm[:ss]}. */
    private static ZoneOffset parseOffset(String offset) {
        if (offset.equalsIgnoreCase("Z")) {
            return ZoneOffset.UTC;
        }
        int sign = offset.charAt(0) == '-' ? -1 : 1;
        String digits = offset.substring(1).replace(":", "");
        int hours = Integer.parseInt(digits.substring(0, 2));
        int minutes = digits.length() >= 4 ? Integer.parseInt(digits.substring(2, 4)) : 0;
        int seconds = digits.length() >= 6 ? Integer.parseInt(digits.substring(4, 6)) : 0;
        return ZoneOffset.ofHoursMinutesSeconds(sign * hours, sign * minutes, sign * seconds);
    }

    /** Parses an ISO-8601 duration ({@code P..Y..M..DT..H..M..S}) into a {@link PgInterval}. */
    private static PgInterval parseIso8601(String text) {
        if (text.isEmpty() || text.charAt(0) != 'P') {
            throw new PgException("not an ISO-8601 interval: " + text);
        }
        int years = 0;
        int months = 0;
        int days = 0;
        int hours = 0;
        int minutes = 0;
        int wholeSeconds = 0;
        int micros = 0;
        boolean inTime = false;
        int i = 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == 'T') {
                inTime = true;
                i++;
                continue;
            }
            int start = i;
            if (text.charAt(i) == '-' || text.charAt(i) == '+') {
                i++;
            }
            while (i < text.length() && (Character.isDigit(text.charAt(i)) || text.charAt(i) == '.')) {
                i++;
            }
            String number = text.substring(start, i);
            if (i >= text.length()) {
                throw new PgException("malformed ISO-8601 interval (missing unit): " + text);
            }
            char unit = text.charAt(i++);
            if (!inTime) {
                switch (unit) {
                    case 'Y' -> years = parseComponent(number, unit, text);
                    case 'M' -> months = parseComponent(number, unit, text);
                    case 'D' -> days = parseComponent(number, unit, text);
                    default -> throw new PgException("unexpected interval unit '" + unit + "' in " + text);
                }
            } else {
                switch (unit) {
                    case 'H' -> hours = parseComponent(number, unit, text);
                    case 'M' -> minutes = parseComponent(number, unit, text);
                    case 'S' -> {
                        int dot = number.indexOf('.');
                        String whole = dot < 0 ? number : number.substring(0, dot);
                        // "-0.5" carries its sign only in the fraction, so keep it explicit.
                        boolean negative = number.startsWith("-");
                        wholeSeconds = whole.isEmpty() || whole.equals("-") || whole.equals("+")
                                ? 0
                                : parseComponent(whole, unit, text);
                        micros = dot < 0 ? 0 : parseMicros(number.substring(dot + 1), negative, text);
                    }
                    default -> throw new PgException("unexpected interval unit '" + unit + "' in " + text);
                }
            }
        }
        return new PgInterval(years, months, days, hours, minutes, wholeSeconds, micros);
    }

    /**
     * Parses one interval component, failing loudly when it is malformed or exceeds the int
     * range {@link PgInterval} can hold (N1.21) -- the previous double-based seconds parse
     * silently clamped huge values instead.
     */
    private static int parseComponent(String number, char unit, String text) {
        try {
            return Integer.parseInt(number);
        } catch (NumberFormatException e) {
            throw new PgException(
                    "interval component " + number + unit + " is malformed or outside the supported range in " + text,
                    e);
        }
    }

    /** Parses a fractional-seconds field to signed microseconds, rounding past six digits. */
    private static int parseMicros(String fraction, boolean negative, String text) {
        long value = 0;
        for (int d = 0; d < 6; d++) {
            char c = d < fraction.length() ? fraction.charAt(d) : '0';
            if (c < '0' || c > '9') {
                throw new PgException("malformed interval seconds fraction in " + text);
            }
            value = value * 10 + (c - '0');
        }
        if (fraction.length() > 6 && fraction.charAt(6) >= '5') {
            value++;
        }
        return (int) (negative ? -value : value);
    }
}
