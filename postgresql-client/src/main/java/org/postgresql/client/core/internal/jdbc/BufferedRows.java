package org.postgresql.client.core.internal.jdbc;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.ResultSummary;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.core.ScrollableResultStream;

/**
 * The cursor half of a {@link ScrollableResultStream}: rows already in memory and a position over
 * them, with the movement and position predicates JDBC's scrollable result sets need.
 *
 * <p>Two streams need exactly this and differ only in what a row is -- core buffers raw wire rows
 * and decodes lazily, the JDBC layer materializes decoded values it can also edit in place. What
 * they had in common was eighteen character-identical methods, which is eighteen places a
 * fence-post fix would have had to land twice.
 *
 * <p>Positions are the interface's: 0-based internally, 1-based to callers, with a distinguished
 * before-first ({@code -1}) and after-last ({@code size()}) that an empty result never reports.
 *
 * <p>Lives in the friend-exported package because core and the JDBC layer both extend it; it is not
 * part of the published surface (ADR-0020).
 *
 * @param <R> the buffered row representation
 */
public abstract class BufferedRows<R> implements ScrollableResultStream {

    private final RowMetadata metadata;
    private final List<R> rows;
    private int cursor = -1;

    protected BufferedRows(RowMetadata metadata, List<R> rows) {
        this.metadata = metadata;
        this.rows = rows;
    }

    /** Points the transient current row at {@code row}; only ever called for a row in range. */
    protected abstract void moveTo(R row);

    /**
     * The buffered rows themselves, live rather than a copy: an updatable result set edits values in
     * place and removes rows, and merging batch results appends to them.
     */
    protected final List<R> bufferedRows() {
        return rows;
    }

    /** The current 0-based index, meaningful only while a row is current. */
    protected final int cursorIndex() {
        return cursor;
    }

    /** Steps the cursor back one, so a {@code next()} after a row is removed resumes in order. */
    protected final void retreatCursor() {
        cursor--;
    }

    @Override
    public boolean next() {
        return seek(cursor + 1);
    }

    @Override
    public boolean previous() {
        return seek(cursor - 1);
    }

    @Override
    public boolean first() {
        return seek(0);
    }

    @Override
    public boolean last() {
        return seek(rows.size() - 1);
    }

    @Override
    public boolean absolute(int row) {
        if (row == 0) {
            cursor = -1;
            return false;
        }
        return seek(row > 0 ? row - 1 : rows.size() + row);
    }

    @Override
    public boolean relative(int offset) {
        return seek(cursor + offset);
    }

    @Override
    public void beforeFirst() {
        cursor = -1;
    }

    @Override
    public void afterLast() {
        cursor = rows.size();
    }

    @Override
    public int size() {
        return rows.size();
    }

    @Override
    public int rowNumber() {
        return cursor >= 0 && cursor < rows.size() ? cursor + 1 : 0;
    }

    @Override
    public boolean isBeforeFirst() {
        return cursor < 0 && !rows.isEmpty();
    }

    @Override
    public boolean isAfterLast() {
        return cursor >= rows.size() && !rows.isEmpty();
    }

    @Override
    public boolean isFirst() {
        return cursor == 0 && !rows.isEmpty();
    }

    @Override
    public boolean isLast() {
        return cursor == rows.size() - 1 && !rows.isEmpty();
    }

    private boolean seek(int target) {
        if (target < 0) {
            cursor = -1;
            return false;
        }
        if (target >= rows.size()) {
            cursor = rows.size();
            return false;
        }
        cursor = target;
        moveTo(rows.get(cursor));
        return true;
    }

    @Override
    public RowMetadata metadata() {
        return metadata;
    }

    /** Buffered rows are complete by construction, so there is no command summary to report. */
    @Override
    public @Nullable ResultSummary summary() {
        return null;
    }

    /**
     * Leaves the cursor after the last row. There is nothing to release -- the live cursor was
     * closed when these rows were drained -- but a closed stream must not still report a current row.
     */
    @Override
    public void close() {
        cursor = rows.size();
    }
}
