package com.jackdb.pgjava.core;

import java.util.Locale;

/**
 * A transaction isolation level (Phase 13). Applied as a {@code BEGIN ISOLATION LEVEL ...}
 * option when a transaction opens, which is the correct timing (versus a session-wide
 * {@code SET SESSION CHARACTERISTICS}).
 */
public enum IsolationLevel {
    READ_UNCOMMITTED("READ UNCOMMITTED"),
    READ_COMMITTED("READ COMMITTED"),
    REPEATABLE_READ("REPEATABLE READ"),
    SERIALIZABLE("SERIALIZABLE");

    private final String sql;

    IsolationLevel(String sql) {
        this.sql = sql;
    }

    /** The SQL spelling for a {@code BEGIN ISOLATION LEVEL} clause. */
    public String sql() {
        return sql;
    }

    /** Parses a level name ({@code read committed}, {@code serializable}, etc.). */
    public static IsolationLevel fromString(String value) {
        if (value == null) {
            throw new PgConfigurationException("isolation level is null");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' ')) {
            case "read uncommitted" -> READ_UNCOMMITTED;
            case "read committed" -> READ_COMMITTED;
            case "repeatable read" -> REPEATABLE_READ;
            case "serializable" -> SERIALIZABLE;
            default -> throw new PgConfigurationException("invalid isolation level: " + value);
        };
    }
}
