package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.ProtocolException;
import com.jackdb.pgjava.protocol.buffer.ByteSlice;
import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code DataRow} ('D'): one result row. An int16 column count followed by
 * each column as an int32 length and that many bytes; a length of -1 means SQL NULL.
 *
 * <p>Columns are decoded as zero-copy {@link ByteSlice} views into the frame payload
 * (or {@code null} for SQL NULL), so no per-column array is allocated during decode
 * (ADR-0005, ADR-0008). A consumer that retains a value copies it out.
 */
public record DataRow(ByteSlice[] columns) implements BackendMessage {

    private static final int NULL_LENGTH = -1;

    public static DataRow decode(PgReadBuffer payload) {
        int count = payload.readUnsignedShort();
        ByteSlice[] columns = new ByteSlice[count];
        for (int i = 0; i < count; i++) {
            int length = payload.readInt();
            if (length == NULL_LENGTH) {
                columns[i] = null;
            } else if (length < 0) {
                throw new ProtocolException("invalid DataRow column length: " + length);
            } else {
                columns[i] = payload.readSlice(length);
            }
        }
        return new DataRow(columns);
    }

    public int columnCount() {
        return columns.length;
    }

    /** Whether column {@code index} (0-based) is SQL NULL. */
    public boolean isNull(int index) {
        return columns[index] == null;
    }

    /** The raw bytes of column {@code index}, or {@code null} for SQL NULL. */
    public ByteSlice column(int index) {
        return columns[index];
    }
}
