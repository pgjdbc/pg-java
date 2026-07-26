package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.message.DataRow;

/**
 * An in-memory, scrollable {@link PgResultStream} over rows drained from a live cursor, retaining
 * each row as an independent copy of its raw column bytes ({@link DataRow#detach}) rather than a
 * vector of decoded objects. Values are decoded lazily on access through the same {@link SimpleRow}
 * codec path the live cursor uses, so:
 *
 * <ul>
 *   <li>{@code getString}/{@code getObject} produce byte-for-byte the same results as the streaming
 *       path -- a bytea renders as its {@code \x} hex literal, a timestamp keeps PostgreSQL's text
 *       form, a boolean is {@code t}/{@code f} -- instead of {@code Object.toString()} of a decoded
 *       value (analysis-013 F1);
 *   <li>a column the caller never reads is never decoded, so one undecodable value (e.g.
 *       {@code numeric 'NaN'}) does not fail the whole query at drain time (analysis-013 F2);
 *   <li>there is a single conversion matrix for buffered and live rows (analysis-013 F12), and the
 *       per-row cost is a raw-bytes slab rather than an {@code Object[]} plus a boxed value per
 *       column (analysis-013 F13).
 * </ul>
 *
 * <p>Draining closes the live stream, which returns the connection to idle -- this is what lets the
 * default (fetch-size 0) result sets coexist across statements on one connection, the interleaving
 * model the JDBC spec prescribes.
 */
final class BufferedResultStream implements ScrollableResultStream {

    private final RowMetadata metadata;
    private final List<DataRow> rows;
    private final SimpleRow row;
    private int cursor = -1;

    private BufferedResultStream(RowMetadata metadata, PgConnection connection, List<DataRow> rows) {
        this.metadata = metadata;
        this.rows = rows;
        this.row = new SimpleRow(metadata, connection);
    }

    /** Drains a live stream into an in-memory stream. */
    public static BufferedResultStream drain(PgResultStream live, PgConnection connection) {
        return drain(live, connection, 0);
    }

    /**
     * Drains a live stream into an in-memory stream, retaining at most {@code maxRows} rows
     * ({@code 0} = all). Closing the live stream (always, even on the {@code maxRows} cap) returns
     * the connection to idle.
     */
    public static BufferedResultStream drain(PgResultStream live, PgConnection connection, int maxRows) {
        RowMetadata metadata = live.metadata();
        List<DataRow> rows = new ArrayList<>();
        while ((maxRows <= 0 || rows.size() < maxRows) && live.next()) {
            // The live row is a transient SimpleRow over a reused DataRow; copy its bytes out so the
            // buffered row survives past the next read and past the live stream's close.
            rows.add(((SimpleRow) live.currentRow()).dataRow().detach());
        }
        live.close();
        return new BufferedResultStream(metadata, connection, rows);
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
        row.update(rows.get(cursor));
        return true;
    }

    @Override
    public Row currentRow() {
        return row;
    }

    @Override
    public RowMetadata metadata() {
        return metadata;
    }

    @Override
    public @Nullable ResultSummary summary() {
        return null;
    }

    @Override
    public void close() {
        cursor = rows.size();
    }
}
