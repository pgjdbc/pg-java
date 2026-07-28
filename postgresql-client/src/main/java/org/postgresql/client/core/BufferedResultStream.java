package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.core.internal.jdbc.BufferedRows;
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
final class BufferedResultStream extends BufferedRows<DataRow> {

    private final SimpleRow row;

    private BufferedResultStream(RowMetadata metadata, PgConnection connection, List<DataRow> rows) {
        super(metadata, rows);
        this.row = new SimpleRow(metadata, connection);
    }

    @Override
    protected void moveTo(DataRow next) {
        row.update(next);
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
        BufferedResultStream buffered = drainResult(live, connection, maxRows);
        live.close();
        return buffered;
    }

    /**
     * Buffers the live stream's <em>current</em> result and leaves the stream open, so the caller can
     * move to a further result of a multi-statement execution ({@link PgResultStream#nextResult()}).
     * The connection stays busy until the caller does that or closes the stream.
     */
    public static BufferedResultStream drainResult(PgResultStream live, PgConnection connection, int maxRows) {
        RowMetadata metadata = live.metadata();
        List<DataRow> rows = new ArrayList<>();
        while ((maxRows <= 0 || rows.size() < maxRows) && live.next()) {
            // The live row is a transient SimpleRow over a reused DataRow; copy its bytes out so the
            // buffered row survives past the next read and past the live stream's close.
            rows.add(RowExposure.transientRow(live.currentRow()).dataRow().detach());
        }
        return new BufferedResultStream(metadata, connection, rows);
    }

    @Override
    public Row currentRow() {
        return row;
    }
}
