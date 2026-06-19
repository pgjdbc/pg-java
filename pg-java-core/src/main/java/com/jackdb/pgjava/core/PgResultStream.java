package com.jackdb.pgjava.core;

/**
 * A pull-based, forward-only cursor over a query result (ADR-0005). The fundamental
 * result primitive; callback/aggregate adapters (Phase 9) are layered on top.
 *
 * <pre>{@code
 * try (PgResultStream rs = connection.execute(sql)) {
 *     while (rs.next()) {
 *         Row row = rs.currentRow();   // transient: valid only until the next next()
 *     }
 * }
 * }</pre>
 *
 * <p>{@link #next()} reads exactly enough off the wire to produce the next row; the
 * full result set is never buffered. The {@link Row} from {@link #currentRow()} is
 * transient and may reuse backing buffers, so consumers that retain data copy it out.
 *
 * <p>Closing drains or discards any remaining rows and returns the connection to a
 * clean, reusable state (the connection-busy contract, ADR-0005).
 */
public interface PgResultStream extends AutoCloseable {

    /** Advances to the next row, returning {@code false} when the result is exhausted. */
    boolean next();

    /** The current row; valid only until the following {@link #next()} call. */
    Row currentRow();

    /** Column metadata for the current result, or an empty descriptor for non-row results. */
    RowMetadata metadata();

    /**
     * The command summary (tag, affected rows). Available once the current result is
     * fully consumed; for non-row commands it is available immediately.
     */
    ResultSummary summary();

    /** Drains/discards remaining rows and frees the result, releasing the connection. */
    @Override
    void close();
}
