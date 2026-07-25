package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class DataRowTest {

    private static void writeColumn(PgWriteBuffer buf, byte[] value) {
        if (value == null) {
            buf.writeInt(-1);
        } else {
            buf.writeInt(value.length);
            buf.writeBytes(value);
        }
    }

    /** Builds a DataRow payload wire buffer for the given columns (a {@code null} column is SQL NULL). */
    private static PgReadBuffer wire(byte[]... columns) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(columns.length);
        for (byte[] column : columns) {
            writeColumn(buf, column);
        }
        return new PgReadBuffer(buf.toByteArray());
    }

    @Test
    void decodesColumnsAndNulls() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(3);
        writeColumn(buf, new byte[] {'4', '2'});
        writeColumn(buf, null);
        writeColumn(buf, new byte[0]); // empty string, not null

        DataRow row = DataRow.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(3, row.columnCount());

        assertFalse(row.isNull(0));
        assertArrayEquals(new byte[] {'4', '2'}, row.column(0).toByteArray());

        assertTrue(row.isNull(1));
        assertNull(row.column(1));

        assertFalse(row.isNull(2));
        assertEquals(0, row.column(2).length());
    }

    @Test
    void exposesPrimitiveColumnMetadata() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(3);
        writeColumn(buf, new byte[] {'4', '2'});
        writeColumn(buf, null); // SQL NULL
        writeColumn(buf, new byte[0]); // empty string, not null

        DataRow row = DataRow.decode(new PgReadBuffer(buf.toByteArray()));
        byte[] p = row.payload();

        // Non-null column 0: offset/length point at the right bytes in the shared payload.
        assertFalse(row.isNull(0));
        assertEquals(2, row.columnLength(0));
        assertEquals('4', p[row.columnOffset(0)]);
        assertEquals('2', p[row.columnOffset(0) + 1]);

        // NULL column 1: length sentinel is -1.
        assertTrue(row.isNull(1));
        assertEquals(-1, row.columnLength(1));

        // Empty non-null column 2: length 0, isNull false; column() still yields a zero-length slice.
        assertFalse(row.isNull(2));
        assertEquals(0, row.columnLength(2));
        assertEquals(0, row.column(2).length());
    }

    @Test
    void decodesZeroColumns() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(0);
        DataRow row = DataRow.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(0, row.columnCount());
    }

    @Test
    void rejectsInvalidNegativeColumnLength() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(1);
        buf.writeInt(-2); // only -1 (NULL) is a valid negative length
        assertThrows(ProtocolException.class, () -> DataRow.decode(new PgReadBuffer(buf.toByteArray())));
    }

    @Test
    void truncatedColumnThrows() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(1);
        buf.writeInt(10); // claims 10 bytes
        buf.writeBytes(new byte[] {1, 2, 3}); // but only 3 present
        assertThrows(ProtocolException.class, () -> DataRow.decode(new PgReadBuffer(buf.toByteArray())));
    }

    @Test
    void readFromReusesTheInstanceAndReflectsTheLatestRow() { // task 3
        DataRow row = new DataRow();
        row.readFrom(wire(new byte[] {'a', 'b'}, new byte[] {'c'}));
        assertEquals(2, row.columnCount());
        assertArrayEquals(new byte[] {'a', 'b'}, row.column(0).toByteArray());

        // Re-fill the same instance from a different (narrower) row.
        row.readFrom(wire(new byte[] {'z'}));
        assertEquals(1, row.columnCount());
        assertArrayEquals(new byte[] {'z'}, row.column(0).toByteArray());
    }

    @Test
    void reusedRowDoesNotExposeStaleWiderColumns() { // task 3
        DataRow row = new DataRow();
        // A wide row grows the reused index array...
        row.readFrom(wire(new byte[] {'a'}, new byte[] {'b'}, new byte[] {'c'}));
        // ...then a narrow row must report only its own columns, not the stale wider slots.
        row.readFrom(wire(new byte[] {'z'}));
        assertEquals(1, row.columnCount());
        assertThrows(IndexOutOfBoundsException.class, () -> row.columnLength(1));
        assertThrows(IndexOutOfBoundsException.class, () -> row.isNull(2));
        assertThrows(IndexOutOfBoundsException.class, () -> row.column(1));
    }

    @Test
    void columnAccessorsRejectOutOfRange() { // task 3
        DataRow row = DataRow.decode(wire(new byte[] {'x'}));
        assertThrows(IndexOutOfBoundsException.class, () -> row.columnOffset(1));
        assertThrows(IndexOutOfBoundsException.class, () -> row.columnLength(-1));
    }
}
