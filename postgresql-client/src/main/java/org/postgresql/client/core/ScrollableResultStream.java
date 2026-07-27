package org.postgresql.client.core;

/**
 * A {@link PgResultStream} whose rows are fully buffered in memory, so the cursor can move freely
 * in both directions and to absolute positions (C23.16). Backs scroll-insensitive JDBC result sets
 * and the default forward-only buffered result set; the JDBC layer drives the random-access methods
 * for {@code TYPE_SCROLL_*} and reads it as a plain forward cursor otherwise.
 *
 * <p>Positions are 1-based row numbers as JDBC uses them; the cursor also has a distinguished
 * before-first and after-last position. Each mover returns whether a row is current afterwards.
 */
public interface ScrollableResultStream extends PgResultStream {

    /**
     * Drains a live cursor into a buffered, scrollable result, retaining at most {@code maxRows}
     * rows ({@code 0} = all) and closing the live stream -- which returns the connection to idle, so
     * results from different statements can be read interleaved (the ADR-0005 JDBC amendment).
     *
     * <p>Rows are kept as their raw column bytes and decoded lazily on access, so a buffered read
     * produces byte-for-byte what the streaming path would, and a column nobody reads is never
     * decoded. This factory is the supported way to obtain one: the implementation is Internal
     * (ADR-0020).
     */
    static ScrollableResultStream buffering(PgResultStream live, PgConnection connection, int maxRows) {
        return BufferedResultStream.drain(live, connection, maxRows);
    }

    /**
     * Like {@link #buffering}, but buffers only the stream's current result and leaves the stream
     * open, for a caller walking the several results of a multi-statement execution
     * ({@link PgResultStream#nextResult()}). The connection stays busy until the caller moves off
     * the last result or closes the stream.
     */
    static ScrollableResultStream bufferingResult(PgResultStream live, PgConnection connection, int maxRows) {
        return BufferedResultStream.drainResult(live, connection, maxRows);
    }

    /** Moves to the previous row; {@code false} (and before-first) when already at the first row. */
    boolean previous();

    /** Moves to the first row; {@code false} only when the result is empty. */
    boolean first();

    /** Moves to the last row; {@code false} only when the result is empty. */
    boolean last();

    /**
     * Moves to the 1-based {@code row} (negative counts back from the end; 0 is before-first),
     * returning whether the landing position is on a row.
     */
    boolean absolute(int row);

    /** Moves {@code offset} rows from the current position (may be negative). */
    boolean relative(int offset);

    /** Positions the cursor before the first row. */
    void beforeFirst();

    /** Positions the cursor after the last row. */
    void afterLast();

    /** The number of buffered rows. */
    int size();

    /** The 1-based number of the current row, or 0 when not on a row. */
    int rowNumber();

    /** Whether the cursor is before the first row (never true for an empty result). */
    boolean isBeforeFirst();

    /** Whether the cursor is after the last row (never true for an empty result). */
    boolean isAfterLast();

    /** Whether the cursor is on the first row. */
    boolean isFirst();

    /** Whether the cursor is on the last row. */
    boolean isLast();
}
