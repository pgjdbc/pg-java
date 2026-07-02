package com.jackdb.pgjava.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.protocol.ProtocolException;
import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import org.junit.jupiter.api.Test;

class DataRowTest {

    private static void writeColumn(PgWriteBuffer buf, byte[] value) {
        if (value == null) {
            buf.writeInt(-1);
        } else {
            buf.writeInt(value.length);
            buf.writeBytes(value);
        }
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
}
