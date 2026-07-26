package org.postgresql.client.protocol.message;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.ByteSlice;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code DataRow} ('D'): one result row. An int16 column count followed by
 * each column as an int32 length and that many bytes; a length of -1 means SQL NULL.
 *
 * <p>Columns are stored as a compact view into the frame payload -- the shared payload
 * {@code byte[]} plus a single {@code int[]} of {@code (offset, length)} pairs (length -1
 * for SQL NULL) -- so decoding a row allocates one small {@code int[]} rather than a wrapper
 * per non-null column (ADR-0005, ADR-0008). {@link #column(int)} builds a zero-copy
 * {@link ByteSlice} on demand for codec callers; hot primitive callers read directly from
 * {@link #payload()} at {@link #columnOffset(int)}/{@link #columnLength(int)} and allocate
 * nothing. A consumer that retains a value copies it out.
 *
 * <p>A {@code DataRow} is a mutable flyweight: {@link #decode} returns a fresh instance, but the
 * decoder may reuse one instance re-filled per row via {@link #readFrom} (task 3). Either way the
 * row is transient -- valid only until the next {@code next()} -- so a consumer that keeps a value
 * copies it out (the row's index array may be re-filled and the shared payload relocated). The
 * reused instance's index array is grown to the widest row seen; the column accessors bounds-check
 * against the current {@link #columnCount()}, so a stale wider slot is never read as a real column.
 */
public final class DataRow implements BackendMessage {

    private static final int NULL_LENGTH = -1;
    private static final int[] EMPTY = new int[0];

    private byte[] payload;
    private int columnCount;
    // Two ints per column: [offset0, length0, offset1, length1, ...]. May be longer than
    // columnCount*2 for a reused instance grown by an earlier, wider row.
    private int[] columns;

    /** Creates an empty reusable row; fill it with {@link #readFrom}. */
    public DataRow() {
        this.payload = EMPTY_PAYLOAD;
        this.columns = EMPTY;
    }

    /** Builds a row from separate per-column offset/length arrays (combined into the paired form). */
    public DataRow(byte[] payload, int[] offsets, int[] lengths) {
        if (offsets.length != lengths.length) {
            throw new IllegalArgumentException("offsets/lengths length mismatch");
        }
        this.payload = payload;
        this.columnCount = lengths.length;
        this.columns = new int[columnCount * 2];
        for (int i = 0; i < columnCount; i++) {
            columns[i * 2] = offsets[i];
            columns[i * 2 + 1] = lengths[i];
        }
    }

    private static final byte[] EMPTY_PAYLOAD = new byte[0];

    /** Decodes a row into a fresh instance. The decode hot path uses {@link #readFrom} to reuse one. */
    public static DataRow decode(PgReadBuffer buf) {
        DataRow row = new DataRow();
        row.readFrom(buf);
        return row;
    }

    /**
     * Re-fills this row from {@code buf}, growing the index array only when a wider row than any seen
     * arrives, so a steady-state result stream allocates no {@code DataRow} or {@code int[]} per row.
     */
    public void readFrom(PgReadBuffer buf) {
        int count = buf.readUnsignedShort();
        int needed = count * 2;
        int[] cols = columns.length >= needed ? columns : new int[needed];
        for (int i = 0; i < count; i++) {
            int length = buf.readInt();
            if (length == NULL_LENGTH) {
                cols[i * 2] = 0;
                cols[i * 2 + 1] = NULL_LENGTH;
            } else if (length < 0) {
                throw new ProtocolException("invalid DataRow column length: " + length);
            } else {
                cols[i * 2] = buf.position();
                buf.skip(length); // bounds-checked; throws ProtocolException on truncation
                cols[i * 2 + 1] = length;
            }
        }
        this.columns = cols;
        this.payload = buf.array();
        this.columnCount = count;
    }

    /**
     * Returns an independent copy of this row that does not alias the shared frame payload, so it
     * survives past the next read (ADR-0005). The copy holds a compact slab of just this row's
     * non-null column bytes plus its own index array -- three allocations regardless of column
     * count -- letting a buffered result set retain rows and decode them lazily through the same
     * codec path as the live cursor (analysis-013 F1/F13).
     */
    public DataRow detach() {
        int total = 0;
        for (int i = 0; i < columnCount; i++) {
            int length = columns[i * 2 + 1];
            if (length > 0) {
                total += length;
            }
        }
        byte[] slab = total == 0 ? EMPTY_PAYLOAD : new byte[total];
        int[] cols = columnCount == 0 ? EMPTY : new int[columnCount * 2];
        int pos = 0;
        for (int i = 0; i < columnCount; i++) {
            int length = columns[i * 2 + 1];
            if (length < 0) {
                cols[i * 2] = 0;
                cols[i * 2 + 1] = NULL_LENGTH;
            } else {
                System.arraycopy(payload, columns[i * 2], slab, pos, length);
                cols[i * 2] = pos;
                cols[i * 2 + 1] = length;
                pos += length;
            }
        }
        DataRow copy = new DataRow();
        copy.payload = slab;
        copy.columns = cols;
        copy.columnCount = columnCount;
        return copy;
    }

    /** The shared frame payload this row views (valid only until the next read; ADR-0005). */
    public byte[] payload() {
        return payload;
    }

    public int columnCount() {
        return columnCount;
    }

    /** Whether column {@code index} (0-based) is SQL NULL. */
    public boolean isNull(int index) {
        return columns[Objects.checkIndex(index, columnCount) * 2 + 1] < 0;
    }

    /** Start offset of column {@code index} within {@link #payload()}; 0 for SQL NULL. */
    public int columnOffset(int index) {
        return columns[Objects.checkIndex(index, columnCount) * 2];
    }

    /** Byte length of column {@code index}, or -1 for SQL NULL. */
    public int columnLength(int index) {
        return columns[Objects.checkIndex(index, columnCount) * 2 + 1];
    }

    /**
     * The raw bytes of column {@code index} as a zero-copy {@link ByteSlice}, or {@code null}
     * for SQL NULL. Constructed lazily; hot primitive callers should prefer {@link #payload()}
     * plus {@link #columnOffset(int)}/{@link #columnLength(int)} to avoid the per-access allocation.
     */
    public @Nullable ByteSlice column(int index) {
        int length = columns[Objects.checkIndex(index, columnCount) * 2 + 1];
        return length < 0 ? null : new ByteSlice(payload, columns[index * 2], length);
    }
}
