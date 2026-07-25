package org.postgresql.jdbc;

import java.util.Locale;

/**
 * Savepoint auto-management mode, re-implemented for source/binary compatibility with
 * {@code org.postgresql.jdbc.AutoSave}. This mirrors the pgjdbc constants and lower-case wire values
 * so code referencing them (for example the {@code autosave} connection property value) compiles and
 * runs unchanged.
 *
 * @see org.postgresql.PGProperty#AUTOSAVE
 */
public enum AutoSave {
    NEVER,
    ALWAYS,
    CONSERVATIVE;

    private final String value;

    AutoSave() {
        value = name().toLowerCase(Locale.ROOT);
    }

    public String value() {
        return value;
    }

    /**
     * Resolves a mode from its wire value (case-insensitive).
     *
     * @param value the wire value (for example {@code "never"})
     * @return the matching mode
     * @throws IllegalArgumentException if {@code value} names no mode
     */
    public static AutoSave of(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
