package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.ProtocolException;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code DataRow} ('D'): one result row. An int16 column count followed by
 * each column as an int32 length and that many bytes; a length of -1 means SQL NULL.
 *
 * <p>Columns are stored as a compact view into the frame payload -- the shared payload
 * {@code byte[]} plus per-column {@code offset}/{@code length} arrays (length -1 for SQL
 * NULL) -- so decoding a row allocates two small {@code int[]} instead of one wrapper
 * object per non-null column (ADR-0005, ADR-0008). {@link #column(int)} builds a zero-copy
 * {@link ByteSlice} on demand for codec callers; hot primitive callers read directly from
 * {@link #payload()} at {@link #columnOffset(int)}/{@link #columnLength(int)} and allocate
 * nothing. A consumer that retains a value copies it out.
 */
public record DataRow(byte[] payload, int[] offsets, int[] lengths) implements BackendMessage {

    private static final int NULL_LENGTH = -1;

    public static DataRow decode(PgReadBuffer buf) {
        int count = buf.readUnsignedShort();
        int[] offsets = new int[count];
        int[] lengths = new int[count];
        for (int i = 0; i < count; i++) {
            int length = buf.readInt();
            if (length == NULL_LENGTH) {
                offsets[i] = 0;
                lengths[i] = NULL_LENGTH;
            } else if (length < 0) {
                throw new ProtocolException("invalid DataRow column length: " + length);
            } else {
                offsets[i] = buf.position();
                buf.skip(length); // bounds-checked; throws ProtocolException on truncation
                lengths[i] = length;
            }
        }
        return new DataRow(buf.array(), offsets, lengths);
    }

    public int columnCount() {
        return lengths.length;
    }

    /** Whether column {@code index} (0-based) is SQL NULL. */
    public boolean isNull(int index) {
        return lengths[index] < 0;
    }

    /** Start offset of column {@code index} within {@link #payload()}; 0 for SQL NULL. */
    public int columnOffset(int index) {
        return offsets[index];
    }

    /** Byte length of column {@code index}, or -1 for SQL NULL. */
    public int columnLength(int index) {
        return lengths[index];
    }

    /**
     * The raw bytes of column {@code index} as a zero-copy {@link ByteSlice}, or {@code null}
     * for SQL NULL. Constructed lazily; hot primitive callers should prefer {@link #payload()}
     * plus {@link #columnOffset(int)}/{@link #columnLength(int)} to avoid the per-access allocation.
     */
    public ByteSlice column(int index) {
        int length = lengths[index];
        return length < 0 ? null : new ByteSlice(payload, offsets[index], length);
    }
}
