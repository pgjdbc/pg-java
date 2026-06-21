package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * The autosave mode for statements inside an explicit transaction (Phase 13).
 *
 * <ul>
 *   <li>{@link #NEVER} (default): a failed statement aborts the whole transaction, and further
 *       commands are rejected until rollback (standard PostgreSQL behavior).
 *   <li>{@link #ALWAYS}: the driver sets an internal SAVEPOINT before each statement and rolls
 *       back to it when the transaction enters the aborted state, so one failed statement does
 *       not abort the rest of the transaction. This adds a round trip per statement.
 * </ul>
 */
public enum Autosave {
    NEVER,
    ALWAYS;

    /** Parses an {@code autosave} value ({@code never} or {@code always}). */
    public static Autosave fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("autosave is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "never" -> NEVER;
            case "always" -> ALWAYS;
            default -> throw new PgConfigurationException("invalid autosave: " + value + " (expected never or always)");
        };
    }
}
