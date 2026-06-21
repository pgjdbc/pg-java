package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * The preferred query-protocol mode (ADR-0012), affecting performance and pooler compatibility.
 *
 * <ul>
 *   <li>{@link #SIMPLE} uses the simple query protocol; parameters are inlined by the caller.
 *       No server-side prepared statements, which suits transaction poolers.
 *   <li>{@link #EXTENDED} (default) uses the extended protocol with Parse/Bind/Execute.
 *   <li>{@link #EXTENDED_FOR_PREPARED} uses the extended protocol only for statements promoted to
 *       server-prepared (Phase 12); other statements use the unnamed fast path.
 *   <li>{@link #UNNAMED_ONLY} uses the extended protocol but never names a statement, so no
 *       server-side statement state accumulates (transaction-pooler friendly).
 * </ul>
 */
public enum QueryMode {
    SIMPLE,
    EXTENDED,
    EXTENDED_FOR_PREPARED,
    UNNAMED_ONLY;

    /** Whether this mode ever creates a named (server-prepared) statement. */
    public boolean allowsNamedStatements() {
        return this == EXTENDED || this == EXTENDED_FOR_PREPARED;
    }

    /** Parses a {@code preferQueryMode} value. */
    public static QueryMode fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("preferQueryMode is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "simple" -> SIMPLE;
            case "extended" -> EXTENDED;
            case "extendedforprepared", "extended-for-prepared" -> EXTENDED_FOR_PREPARED;
            case "unnamedonly", "unnamed-only", "extendedunnamed" -> UNNAMED_ONLY;
            default -> throw new PgConfigurationException("invalid preferQueryMode: " + value);
        };
    }
}
