package org.postgresql.util;

import java.sql.SQLException;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import org.postgresql.client.core.PgInterval;

/**
 * pgjdbc-compatible {@code interval} value (N4.3). Holds the six PostgreSQL interval components
 * (years, months, days, hours, minutes, and fractional seconds) independently, matching pgjdbc's
 * {@code org.postgresql.util.PGInterval}.
 *
 * <p>{@link #setValue(String)} accepts both the ISO-8601 form the pg-java driver emits under its
 * forced {@code IntervalStyle=iso_8601} (e.g. {@code P1Y2M3DT4H5M6S}) and the traditional
 * space-delimited PostgreSQL/pgjdbc form (e.g. {@code 1 years 2 mons 3 days 4 hours 5 mins 6 secs},
 * optionally with a {@code @} prefix, an {@code ago} suffix, or an {@code HH:MM:SS} clock segment).
 * {@link #getValue()} renders the space-delimited form, which PostgreSQL accepts on input.
 * {@link #from(PgInterval)} and {@link #toPgInterval()} bridge to the core value.
 */
public class PGInterval extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    private int years;
    private int months;
    private int days;
    private int hours;
    private int minutes;
    // Seconds are stored as whole + microsecond components (as pgjdbc does), so getValue() and a
    // getValue()->parse round-trip agree exactly instead of drifting through a double.
    private int wholeSeconds;
    private int microSeconds;
    // True when this value is SQL NULL; getValue() then returns null rather than a zero interval.
    private boolean isNull;

    /** Constructs a zero interval. */
    public PGInterval() {
        setType("interval");
    }

    /** Parses a PostgreSQL interval text representation (ISO-8601 or space-delimited). */
    public PGInterval(String value) throws SQLException {
        this();
        setValue(value);
    }

    /** Constructs from components; {@code seconds} carries any fractional part. */
    public PGInterval(int years, int months, int days, int hours, int minutes, double seconds) {
        this();
        setValue(years, months, days, hours, minutes, seconds);
    }

    /** Bridges a core {@link PgInterval} into the pgjdbc-shaped value. */
    public static PGInterval from(PgInterval core) {
        return new PGInterval(
                core.years(),
                core.months(),
                core.days(),
                core.hours(),
                core.minutes(),
                core.seconds() + core.microseconds() / 1_000_000d);
    }

    /** Converts this interval to the core {@link PgInterval} record (microsecond precision). */
    public PgInterval toPgInterval() {
        return new PgInterval(years, months, days, hours, minutes, wholeSeconds, microSeconds);
    }

    /** Sets all six components at once. */
    public void setValue(int years, int months, int days, int hours, int minutes, double seconds) {
        this.isNull = false;
        this.years = years;
        this.months = months;
        this.days = days;
        this.hours = hours;
        this.minutes = minutes;
        setSeconds(seconds);
    }

    @Override
    public void setValue(String value) throws SQLException {
        setValue(0, 0, 0, 0, 0, 0);
        if (value == null) {
            isNull = true;
            return;
        }
        String text = value.trim();
        if (text.isEmpty()) {
            return;
        }
        try {
            if (text.charAt(0) == 'P') {
                parseIso8601(text);
            } else {
                parseTraditional(text);
            }
        } catch (NumberFormatException | IndexOutOfBoundsException e) {
            // A quantity that is not a number, or text cut off mid-token: still bad input, which
            // this method reports as an SQLException.
            throw new SQLException("malformed interval: " + text, e);
        }
    }

    @Override
    public String getValue() {
        if (isNull) {
            return null;
        }
        // Mirror pgjdbc: skip zero units, and render seconds from whole+micros components with
        // fixed (non-scientific) formatting, so PostgreSQL accepts the text on input.
        StringBuilder sb = new StringBuilder(64);
        appendUnit(sb, years, " years");
        appendUnit(sb, months, " mons");
        appendUnit(sb, days, " days");
        appendUnit(sb, hours, " hours");
        appendUnit(sb, minutes, " mins");

        if (sb.length() == 0 || wholeSeconds != 0 || microSeconds != 0) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            if (wholeSeconds < 0 || microSeconds < 0) {
                // e.g. -0.73 has wholeSeconds == 0, so the micros carry the sign
                sb.append('-');
            }
            sb.append(Math.abs(wholeSeconds));
            if (microSeconds != 0) {
                sb.append('.');
                int microsStart = sb.length();
                sb.append(Math.abs(microSeconds));
                int microsEnd = sb.length();
                int prefixZeros = 6 - (microsEnd - microsStart);
                while (microsEnd > microsStart && sb.charAt(microsEnd - 1) == '0') {
                    microsEnd--;
                }
                sb.setLength(microsEnd);
                sb.insert(microsStart, "000000", 0, prefixZeros);
            }
            sb.append(" secs");
        }
        return sb.toString();
    }

    private static void appendUnit(StringBuilder sb, int value, String unit) {
        if (value == 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(value).append(unit);
    }

    private void parseIso8601(String text) throws SQLException {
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
            if (c == '-' || c == '+') {
                i++;
            }
            while (i < text.length() && (Character.isDigit(text.charAt(i)) || text.charAt(i) == '.')) {
                i++;
            }
            if (i >= text.length() || i == start) {
                throw new SQLException("malformed ISO-8601 interval: " + text);
            }
            String number = text.substring(start, i);
            char unit = text.charAt(i++);
            if (!inTime) {
                switch (unit) {
                    case 'Y' -> years = Integer.parseInt(number);
                    case 'M' -> months = Integer.parseInt(number);
                    case 'D' -> days = Integer.parseInt(number);
                    default -> throw new SQLException("unexpected interval unit '" + unit + "' in " + text);
                }
            } else {
                switch (unit) {
                    case 'H' -> hours = Integer.parseInt(number);
                    case 'M' -> minutes = Integer.parseInt(number);
                    case 'S' -> setSeconds(Double.parseDouble(number));
                    default -> throw new SQLException("unexpected interval unit '" + unit + "' in " + text);
                }
            }
        }
    }

    private void parseTraditional(String text) throws SQLException {
        String body = text;
        boolean negate = false;
        if (body.startsWith("@")) {
            body = body.substring(1).trim();
        }
        if (body.toLowerCase(Locale.ROOT).endsWith("ago")) {
            negate = true;
            body = body.substring(0, body.length() - 3).trim();
        }
        String[] tokens = body.split("\\s+");
        String pending = null;
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            if (token.indexOf(':') >= 0) {
                parseClock(token);
                pending = null;
                continue;
            }
            if (pending == null) {
                pending = token;
                continue;
            }
            assignUnit(pending, token, text);
            pending = null;
        }
        if (pending != null) {
            throw new SQLException("dangling interval quantity '" + pending + "' in " + text);
        }
        if (negate) {
            setValue(-years, -months, -days, -hours, -minutes, -getSeconds());
        }
    }

    private void assignUnit(String number, String unit, String original) throws SQLException {
        String u = unit.toLowerCase(Locale.ROOT);
        if (u.endsWith(",")) {
            u = u.substring(0, u.length() - 1);
        }
        switch (u) {
            case "year", "years" -> years = Integer.parseInt(number);
            case "mon", "mons", "month", "months" -> months = Integer.parseInt(number);
            case "day", "days" -> days = Integer.parseInt(number);
            case "hour", "hours" -> hours = Integer.parseInt(number);
            case "min", "mins", "minute", "minutes" -> minutes = Integer.parseInt(number);
            case "sec", "secs", "second", "seconds" -> setSeconds(Double.parseDouble(number));
            default -> throw new SQLException("unrecognized interval unit '" + unit + "' in " + original);
        }
    }

    private void parseClock(String token) throws SQLException {
        int sign = 1;
        String clock = token;
        if (clock.startsWith("-")) {
            sign = -1;
            clock = clock.substring(1);
        } else if (clock.startsWith("+")) {
            clock = clock.substring(1);
        }
        String[] parts = clock.split(":");
        if (parts.length < 2 || parts.length > 3) {
            throw new SQLException("malformed interval time segment: " + token);
        }
        hours = sign * Integer.parseInt(parts[0]);
        minutes = sign * Integer.parseInt(parts[1]);
        setSeconds(parts.length == 3 ? sign * Double.parseDouble(parts[2]) : 0);
    }

    public int getYears() {
        return years;
    }

    public void setYears(int years) {
        this.years = years;
    }

    public int getMonths() {
        return months;
    }

    public void setMonths(int months) {
        this.months = months;
    }

    public int getDays() {
        return days;
    }

    public void setDays(int days) {
        this.days = days;
    }

    public int getHours() {
        return hours;
    }

    public void setHours(int hours) {
        this.hours = hours;
    }

    public int getMinutes() {
        return minutes;
    }

    public void setMinutes(int minutes) {
        this.minutes = minutes;
    }

    public double getSeconds() {
        return wholeSeconds + microSeconds / 1_000_000d;
    }

    /**
     * Sets the fractional seconds. Validates as pgjdbc does: rejects NaN/Infinity and values whose
     * whole-seconds part falls outside the {@code int} range, so bad input fails here rather than
     * producing an interval the server rejects. The value is stored as whole + microsecond
     * components so a {@link #getValue()} round-trip is exact.
     */
    public void setSeconds(double seconds) {
        if (Double.isNaN(seconds)) {
            throw new IllegalArgumentException("Number of seconds must not be NaN");
        }
        // Math.round saturates at Long.MAX_VALUE/MIN_VALUE, so this cannot overflow even for an
        // infinite or extremely large argument.
        long totalMicros = Math.round(seconds * 1_000_000d);
        long newWholeSeconds = totalMicros / 1_000_000L;
        if (newWholeSeconds < Integer.MIN_VALUE || newWholeSeconds > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Number of whole seconds should be within Integer.MIN_VALUE...Integer.MAX_VALUE");
        }
        this.wholeSeconds = (int) newWholeSeconds;
        this.microSeconds = (int) (totalMicros % 1_000_000L);
    }

    /** The whole-seconds component. */
    public int getWholeSeconds() {
        return wholeSeconds;
    }

    /** The fractional-seconds component expressed in microseconds. */
    public int getMicroSeconds() {
        return microSeconds;
    }

    /**
     * Rolls this interval onto {@code cal}, field by field, matching pgjdbc: microseconds are
     * rounded to the nearest millisecond because {@link Calendar} has no finer resolution.
     */
    public void add(Calendar cal) {
        int micros = getMicroSeconds();
        int milliseconds = (micros + (micros < 0 ? -500 : 500)) / 1000 + getWholeSeconds() * 1000;
        cal.add(Calendar.MILLISECOND, milliseconds);
        cal.add(Calendar.MINUTE, getMinutes());
        cal.add(Calendar.HOUR, getHours());
        cal.add(Calendar.DAY_OF_MONTH, getDays());
        cal.add(Calendar.MONTH, getMonths());
        cal.add(Calendar.YEAR, getYears());
    }

    /** Rolls this interval onto {@code date} in place. */
    public void add(Date date) {
        Calendar cal = Calendar.getInstance();
        cal.setTime(date);
        add(cal);
        date.setTime(cal.getTime().getTime());
    }

    /** Adds this interval's fields into {@code interval} (mutating the argument, as pgjdbc does). */
    public void add(PGInterval interval) {
        interval.setValue(
                interval.getYears() + getYears(),
                interval.getMonths() + getMonths(),
                interval.getDays() + getDays(),
                interval.getHours() + getHours(),
                interval.getMinutes() + getMinutes(),
                interval.getSeconds() + getSeconds());
    }

    /** Multiplies each field of this interval by {@code factor}, without normalization. */
    public void scale(int factor) {
        setValue(
                factor * getYears(),
                factor * getMonths(),
                factor * getDays(),
                factor * getHours(),
                factor * getMinutes(),
                factor * getSeconds());
    }

    @Override
    public boolean equals(Object obj) {
        if (!(obj instanceof PGInterval other)) {
            return false;
        }
        return years == other.years
                && months == other.months
                && days == other.days
                && hours == other.hours
                && minutes == other.minutes
                && wholeSeconds == other.wholeSeconds
                && microSeconds == other.microSeconds;
    }

    @Override
    public int hashCode() {
        return (((((years * 31 + months) * 31 + days) * 31 + hours) * 31 + minutes) * 31 + wholeSeconds) * 31
                + microSeconds;
    }
}
