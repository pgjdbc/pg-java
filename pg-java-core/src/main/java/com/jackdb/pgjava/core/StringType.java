package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * How a String query parameter is typed on the wire (ADR-0011), mirroring libpq/pgjdbc's
 * {@code stringtype} knob.
 *
 * <ul>
 *   <li>{@link #VARCHAR} (default) declares the parameter as {@code varchar}, which is what most
 *       applications expect.
 *   <li>{@link #UNSPECIFIED} sends an unspecified type OID and lets the server infer it from
 *       context, which is needed when binding a String to a non-text column (for example an enum
 *       or a date) without an explicit cast.
 * </ul>
 */
public enum StringType {
    VARCHAR,
    UNSPECIFIED;

    /** Parses a {@code stringtype} value ({@code varchar} or {@code unspecified}). */
    public static StringType fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("stringtype is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "varchar" -> VARCHAR;
            case "unspecified" -> UNSPECIFIED;
            default ->
                throw new PgConfigurationException(
                        "invalid stringtype: " + value + " (expected varchar or unspecified)");
        };
    }
}
