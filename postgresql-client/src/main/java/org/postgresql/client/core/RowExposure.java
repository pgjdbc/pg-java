package org.postgresql.client.core;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.message.DataRow;

/**
 * Row-exposure mechanics shared by the pull and pipeline result streams: the current-row guard
 * and the opt-in per-value size cap (ADR-0008) applied before a row is handed to the caller.
 */
final class RowExposure {

    private RowExposure() {}

    /**
     * Whether a handed-out row is wrapped so reading it after the cursor moved on fails instead of
     * silently returning another row's values (N7.3). Off by default: wrapping costs an allocation
     * per row on the hot path, and the contract it enforces (ADR-0005) is not violated by correct
     * code. Turn it on for a test or CI run with
     * {@code -Dorg.postgresql.client.checkRowLifetime=true}.
     *
     * <p>Read once into a static final so the JIT folds the branch away entirely when it is off.
     */
    static final boolean LIFETIME_CHECKS = Boolean.getBoolean("org.postgresql.client.checkRowLifetime");

    /**
     * The transient row behind a possibly-wrapped one, for the internal callers that need its raw
     * bytes rather than a decoded value. Goes through the lifetime check when one is in place, so
     * unwrapping cannot be a way around it.
     */
    static SimpleRow transientRow(Row row) {
        return row instanceof CheckedRow checked ? checked.live() : (SimpleRow) row;
    }

    /** Returns {@code row} when one is exposed, else the uniform no-current-row error. */
    static Row currentRow(boolean rowAvailable, @Nullable Row row) {
        if (!rowAvailable) {
            throw new IllegalStateException(
                    "no current row: call next() and check it returned true before currentRow()");
        }
        Row exposed = Objects.requireNonNull(row, "an exposed row is set before rowAvailable");
        // Only the transient row needs checking: a buffered row owns its own bytes and stays valid.
        return LIFETIME_CHECKS && exposed instanceof SimpleRow simple ? new CheckedRow(simple) : exposed;
    }

    /**
     * Enforces the opt-in per-value cap (ADR-0008) before a row is exposed. Values are zero-copy
     * slices of an already-buffered frame (allocation is bounded by maxMessageLength), so this is
     * a fail-fast policy check rather than an allocation guard: on violation {@code onViolation}
     * runs first (each stream's own cleanup -- drain-and-release, or close), then the error is
     * rethrown.
     */
    static void checkValueLengths(SizeLimits limits, DataRow dataRow, Runnable onViolation) {
        if (!limits.limitsValues()) {
            return;
        }
        for (int i = 0; i < dataRow.columnCount(); i++) {
            int length = dataRow.columnLength(i);
            if (length < 0) {
                continue; // SQL NULL
            }
            try {
                limits.checkValueLength(length);
            } catch (PgException tooLarge) {
                onViolation.run();
                throw tooLarge;
            }
        }
    }
}
