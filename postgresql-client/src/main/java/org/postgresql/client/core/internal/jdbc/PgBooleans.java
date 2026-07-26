package org.postgresql.client.core.internal.jdbc;

import org.jspecify.annotations.Nullable;

/**
 * PostgreSQL's boolean text tokens, parsed in one place so every reader of a bool value (row
 * getters, the bool codec, JDBC coercions) accepts the identical set: {@code t/true/1/y/yes/on}
 * and {@code f/false/0/n/no/off}.
 */
public final class PgBooleans {

    private PgBooleans() {}

    /**
     * Parses a PostgreSQL boolean token, or returns null when {@code value} is not one, letting
     * each call site raise its own error type with its own context. Tokens are matched exactly
     * (the lowercase forms the server emits and accepts canonically); a caller accepting
     * user-typed input normalizes case first.
     */
    public static @Nullable Boolean parseOrNull(String value) {
        return switch (value) {
            case "t", "true", "1", "y", "yes", "on" -> Boolean.TRUE;
            case "f", "false", "0", "n", "no", "off" -> Boolean.FALSE;
            default -> null;
        };
    }
}
