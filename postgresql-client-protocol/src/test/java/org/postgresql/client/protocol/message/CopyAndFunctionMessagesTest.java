package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class CopyAndFunctionMessagesTest {

    private static PgReadBuffer copyBody(int overallFormat, int... columnFormats) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte(overallFormat);
        buf.writeShort(columnFormats.length);
        for (int f : columnFormats) {
            buf.writeShort(f);
        }
        return new PgReadBuffer(buf.toByteArray());
    }

    @Test
    void copyInResponseDecodesFormats() {
        CopyInResponse r = CopyInResponse.decode(copyBody(ProtocolConstants.FORMAT_BINARY, 1, 1, 1));
        assertEquals(ProtocolConstants.FORMAT_BINARY, r.overallFormat());
        assertEquals(3, r.columnCount());
        assertArrayEquals(new int[] {1, 1, 1}, r.columnFormatCodes());
    }

    @Test
    void copyOutResponseDecodesFormats() {
        CopyOutResponse r = CopyOutResponse.decode(copyBody(ProtocolConstants.FORMAT_TEXT, 0, 0));
        assertEquals(ProtocolConstants.FORMAT_TEXT, r.overallFormat());
        assertArrayEquals(new int[] {0, 0}, r.columnFormatCodes());
    }

    @Test
    void copyBothResponseDecodesFormats() {
        CopyBothResponse r = CopyBothResponse.decode(copyBody(0));
        assertEquals(0, r.overallFormat());
        assertEquals(0, r.columnCount());
    }

    @Test
    void copyDataCarriesRawBytes() {
        byte[] chunk = {1, 2, 3, 4, 5};
        CopyData d = CopyData.decode(new PgReadBuffer(chunk));
        assertArrayEquals(chunk, d.data());
    }

    @Test
    void copyDoneIsSingleton() {
        assertEquals(new CopyDone(), CopyDone.decode());
    }

    @Test
    void functionCallResponseDecodesValue() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(3);
        buf.writeBytes(new byte[] {7, 8, 9});
        FunctionCallResponse r = FunctionCallResponse.decode(new PgReadBuffer(buf.toByteArray()));
        assertFalse(r.isNull());
        assertArrayEquals(new byte[] {7, 8, 9}, r.result());
    }

    @Test
    void functionCallResponseDecodesNull() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(-1);
        FunctionCallResponse r = FunctionCallResponse.decode(new PgReadBuffer(buf.toByteArray()));
        assertTrue(r.isNull());
        assertNull(r.result());
    }

    @Test
    void functionCallResponseRejectsInvalidLength() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(-2);
        assertThrows(ProtocolException.class, () -> FunctionCallResponse.decode(new PgReadBuffer(buf.toByteArray())));
    }
}
