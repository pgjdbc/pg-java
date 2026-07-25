package org.postgresql.client.core;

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
        return ConfigValues.parse("autosave", value, "never or always", v -> switch (v) {
            case "never" -> NEVER;
            case "always" -> ALWAYS;
            default -> null;
        });
    }
}
