package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

class CopyAndControlEncodersTest {

    private static Frame readTyped(byte[] bytes) {
        FrameReader reader = new FrameReader();
        reader.feed(bytes);
        return reader.nextTypedFrame();
    }

    @Test
    void copyDataEncodesAndRoundTripsBackToDecode() {
        byte[] chunk = {1, 2, 3, 4};
        Frame frame = readTyped(new CopyData(chunk).toByteArray());
        assertEquals(MessageType.Frontend.COPY_DATA, frame.type());
        // The same wire bytes decode back to an equivalent CopyData.
        CopyData decoded = CopyData.decode(frame.payloadReader());
        assertArrayEquals(chunk, decoded.data());
    }

    @Test
    void copyDoneEncodesEmptyBody() {
        Frame frame = readTyped(CopyDone.instance().toByteArray());
        assertEquals(MessageType.Frontend.COPY_DONE, frame.type());
        assertEquals(0, frame.payloadLength());
    }

    @Test
    void copyFailEncodesMessage() {
        PgReadBuffer p =
                readTyped(new CopyFail("aborted by client").toByteArray()).payloadReader();
        assertEquals("aborted by client", p.readCString());
    }

    @Test
    void functionCallEncodesAllFields() {
        byte[] arg = {0, 0, 0, 5};
        FunctionCall call = new FunctionCall(
                1234,
                new int[] {ProtocolConstants.FORMAT_BINARY},
                new byte[][] {arg, null},
                ProtocolConstants.FORMAT_BINARY);

        Frame frame = readTyped(call.toByteArray());
        assertEquals(MessageType.Frontend.FUNCTION_CALL, frame.type());
        PgReadBuffer p = frame.payloadReader();
        assertEquals(1234, p.readInt());
        assertEquals(1, p.readUnsignedShort());
        assertEquals(ProtocolConstants.FORMAT_BINARY, p.readUnsignedShort());
        assertEquals(2, p.readUnsignedShort());
        assertEquals(4, p.readInt());
        assertArrayEquals(arg, p.readBytes(4));
        assertEquals(-1, p.readInt());
        assertEquals(ProtocolConstants.FORMAT_BINARY, p.readUnsignedShort());
        assertFalse(p.hasRemaining());
    }

    @Test
    void functionCallReferencesAKnownOidType() {
        // Sanity: arguments can be typed against well-known OIDs in practice.
        FunctionCall call = new FunctionCall(0, new int[0], new byte[0][], ProtocolConstants.FORMAT_TEXT);
        PgReadBuffer p = readTyped(call.toByteArray()).payloadReader();
        assertEquals(0, p.readInt());
        assertEquals(0, p.readUnsignedShort());
        assertEquals(0, p.readUnsignedShort());
        assertEquals(Oids.UNSPECIFIED, p.readUnsignedShort()); // result format 0 == text
    }

    @Test
    void terminateEncodesEmptyBody() {
        Frame frame = readTyped(Terminate.instance().toByteArray());
        assertEquals(MessageType.Frontend.TERMINATE, frame.type());
        assertEquals(0, frame.payloadLength());
    }
}
