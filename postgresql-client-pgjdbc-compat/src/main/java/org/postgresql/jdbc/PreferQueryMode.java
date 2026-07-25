package org.postgresql.jdbc;

/**
 * Query-execution mode, re-implemented for source/binary compatibility with
 * {@code org.postgresql.jdbc.PreferQueryMode}: {@code simple} uses only 'Q' execute messages (text
 * mode), {@code extended} always uses bind/execute, and {@code extendedForPrepared} uses extended
 * for prepared statements only. This mirrors the pgjdbc constants and wire values so code
 * referencing them (for example the {@code preferQueryMode} connection property value) compiles and
 * runs unchanged.
 *
 * @see org.postgresql.PGProperty#PREFER_QUERY_MODE
 */
public enum PreferQueryMode {
    SIMPLE("simple"),
    EXTENDED_FOR_PREPARED("extendedForPrepared"),
    EXTENDED("extended"),
    EXTENDED_CACHE_EVERYTHING("extendedCacheEverything");

    private final String value;

    PreferQueryMode(String value) {
        this.value = value;
    }

    /**
     * Resolves a mode from its wire value, defaulting to {@link #EXTENDED} when unknown.
     *
     * @param mode the wire value (for example {@code "simple"})
     * @return the matching mode, or {@link #EXTENDED}
     */
    public static PreferQueryMode of(String mode) {
        for (PreferQueryMode preferQueryMode : values()) {
            if (preferQueryMode.value.equals(mode)) {
                return preferQueryMode;
            }
        }
        return EXTENDED;
    }

    public String value() {
        return value;
    }
}
