package com.jackdb.pgjava.jdbc;

import java.time.ZoneId;
import java.util.Calendar;

/**
 * Shared temporal-conversion helpers for the JDBC layer's Calendar-parameterized getters and
 * setters.
 */
final class JdbcTemporals {

    private JdbcTemporals() {}

    /** The calendar's time zone, or the JVM default when no calendar is given. */
    static ZoneId zoneOf(Calendar cal) {
        return cal == null ? ZoneId.systemDefault() : cal.getTimeZone().toZoneId();
    }
}
