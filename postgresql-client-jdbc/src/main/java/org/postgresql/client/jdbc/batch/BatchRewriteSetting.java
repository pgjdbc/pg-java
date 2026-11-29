package org.postgresql.client.jdbc.batch;

import java.util.Locale;

/**
 * The parsed value of the {@code rewriteBatchUsingArrays} connection property, which selects a
 * {@link BatchArrayRewriter} (ADR-0014). This classifies the property text; resolving a {@link Mode#LATEST}
 * or {@link Mode#PINNED} setting to a concrete rewriter happens later against the rewriter registry.
 *
 * <ul>
 *   <li>unset / {@code off} / {@code false} / {@code no} / {@code 0} / {@code disable[d]} -- disabled
 *       (the default): batches run statement-by-statement.
 *   <li>{@code on} / {@code yes} / {@code true} / {@code 1} / {@code latest} / {@code default} -- the
 *       latest built-in rewriter. It pins to a fixed built-in version at resolution time, not
 *       "whatever is newest at runtime", so a driver upgrade never silently changes which statements
 *       are rewritten.
 *   <li>any other token -- a pinned selector: a specific built-in rewriter id/version (for example
 *       {@code builtin/insert@1}) or the fully-qualified class name of a custom rewriter.
 * </ul>
 */
public record BatchRewriteSetting(Mode mode, String selector) {

    /** Which kind of selection the property expressed. */
    public enum Mode {
        /** Rewriting is off. */
        DISABLED,
        /** Use the latest built-in rewriter (pinned to a fixed version when resolved). */
        LATEST,
        /** Use the rewriter named by {@link BatchRewriteSetting#selector()}. */
        PINNED
    }

    /** The disabled default. */
    public static final BatchRewriteSetting DISABLED = new BatchRewriteSetting(Mode.DISABLED, null);

    public BatchRewriteSetting {
        if (mode == null) {
            throw new IllegalArgumentException("mode must not be null");
        }
        if ((mode == Mode.PINNED) == (selector == null)) {
            throw new IllegalArgumentException("selector must be set for PINNED and null otherwise");
        }
    }

    /** Whether rewriting is enabled at all. */
    public boolean enabled() {
        return mode != Mode.DISABLED;
    }

    /**
     * Parses a {@code rewriteBatchUsingArrays} property value. A null, blank, or off-like value is
     * {@link #DISABLED}; an on-like value is {@link Mode#LATEST}; anything else is a {@link Mode#PINNED}
     * selector (the original, untrimmed-of-case token, whitespace-trimmed).
     */
    public static BatchRewriteSetting fromProperty(String value) {
        if (value == null) {
            return DISABLED;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return DISABLED;
        }
        return switch (trimmed.toLowerCase(Locale.ROOT)) {
            case "off", "false", "no", "0", "disable", "disabled" -> DISABLED;
            case "on", "yes", "true", "1", "latest", "default" -> new BatchRewriteSetting(Mode.LATEST, null);
            default -> new BatchRewriteSetting(Mode.PINNED, trimmed);
        };
    }
}
