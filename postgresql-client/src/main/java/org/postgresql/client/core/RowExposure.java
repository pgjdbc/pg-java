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

    /** Returns {@code row} when one is exposed, else the uniform no-current-row error. */
    static Row currentRow(boolean rowAvailable, @Nullable Row row) {
        if (!rowAvailable) {
            throw new IllegalStateException(
                    "no current row: call next() and check it returned true before currentRow()");
        }
        return Objects.requireNonNull(row, "an exposed row is set before rowAvailable");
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
