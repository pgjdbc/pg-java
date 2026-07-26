package org.postgresql.client.core;

import java.util.Locale;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * The shared parse scaffold for the config enums' {@code fromString} factories: null-check with
 * the property's name, trim + lowercase, dispatch to the enum's own token switch (which returns
 * null for an unknown token), and the uniform invalid-value error, optionally carrying an
 * "expected ..." hint. Each enum keeps only its token mapping.
 */
final class ConfigValues {

    private ConfigValues() {}

    /** Parses a config token; {@code lookup} maps the normalized token to a value, null = invalid. */
    static <E> E parse(String property, String value, @Nullable String expectedHint, Function<String, E> lookup) {
        if (value == null) {
            throw new PgConfigurationException(property + " is null");
        }
        E parsed = lookup.apply(value.trim().toLowerCase(Locale.ROOT));
        if (parsed == null) {
            throw new PgConfigurationException("invalid " + property + ": " + value
                    + (expectedHint == null ? "" : " (expected " + expectedHint + ")"));
        }
        return parsed;
    }

    /**
     * {@link #parse} for multi-word tokens: also folds {@code -} and {@code _} to spaces before
     * dispatch (pgjdbc accepts {@code read-committed}, {@code read_committed}, ...).
     */
    static <E> E parseWords(String property, String value, Function<String, E> lookup) {
        if (value == null) {
            throw new PgConfigurationException(property + " is null");
        }
        E parsed = lookup.apply(
                value.trim().toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' '));
        if (parsed == null) {
            throw new PgConfigurationException("invalid " + property + ": " + value);
        }
        return parsed;
    }
}
