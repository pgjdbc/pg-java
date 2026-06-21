package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * Which server in a multi-host configuration a connection should land on (Phase 20), determined
 * by the server's read-only state ({@code show transaction_read_only}).
 *
 * <ul>
 *   <li>{@link #ANY} accepts the first host that connects.
 *   <li>{@link #PRIMARY} requires a read-write server; {@link #SECONDARY} requires a read-only one.
 *   <li>{@link #PREFER_PRIMARY}/{@link #PREFER_SECONDARY} try the preferred type across all hosts,
 *       then fall back to any host on a second pass.
 * </ul>
 */
public enum TargetServerType {
    ANY,
    PRIMARY,
    SECONDARY,
    PREFER_PRIMARY,
    PREFER_SECONDARY;

    /** Whether this type allows a fallback-to-any second pass. */
    public boolean isPreferred() {
        return this == PREFER_PRIMARY || this == PREFER_SECONDARY;
    }

    /** Whether a server with the given read-only state is acceptable for this type. */
    public boolean accepts(boolean readOnly) {
        return switch (this) {
            case ANY -> true;
            case PRIMARY, PREFER_PRIMARY -> !readOnly;
            case SECONDARY, PREFER_SECONDARY -> readOnly;
        };
    }

    /** Parses a {@code targetServerType} value (libpq/pgjdbc spellings). */
    public static TargetServerType fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("targetServerType is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' ')) {
            case "any" -> ANY;
            case "primary", "master", "read write", "readwrite" -> PRIMARY;
            case "secondary", "standby", "slave", "read only", "readonly" -> SECONDARY;
            case "prefer primary", "preferprimary" -> PREFER_PRIMARY;
            case "prefer secondary", "prefersecondary", "prefer standby" -> PREFER_SECONDARY;
            default -> throw new PgConfigurationException("invalid targetServerType: " + value);
        };
    }
}
