package org.postgresql.client.protocol.framing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FrameWriterTest {

    @Test
    void writesTypedMessageWithCorrectLengthPrefix() {
        FrameWriter writer = new FrameWriter();
        writer.beginMessage((byte) 'Q');
        writer.buffer().writeCString("SELECT 1");
        writer.endMessage();

        byte[] bytes = writer.toByteArray();
        assertEquals((byte) 'Q', bytes[0]);
        int length = (bytes[1] & 0xFF) << 24 | (bytes[2] & 0xFF) << 16 | (bytes[3] & 0xFF) << 8 | (bytes[4] & 0xFF);
        // 4 length bytes + "SELECT 1" (8) + NUL (1) = 13; the type byte is not counted.
        assertEquals(13, length);
        assertEquals(1 + 13, bytes.length);
    }

    @Test
    void typedMessageRoundTripsThroughReader() {
        byte[] payload = {1, 2, 3, 4, 5};
        FrameWriter writer = new FrameWriter();
        writer.message((byte) 'D', b -> b.writeBytes(payload));

        FrameReader reader = new FrameReader();
        reader.feed(writer.toByteArray());
        Frame frame = reader.nextTypedFrame();
        assertTrue(frame.typed());
        assertEquals((byte) 'D', frame.type());
        assertArrayEquals(payload, frame.payload());
    }

    @Test
    void typelessMessageRoundTripsThroughReader() {
        FrameWriter writer = new FrameWriter();
        writer.typelessMessage(b -> {
            b.writeInt(196608); // protocol 3.0, as in a StartupMessage
            b.writeCString("user");
            b.writeCString("postgres");
            b.writeByte(0);
        });

        FrameReader reader = new FrameReader();
        reader.feed(writer.toByteArray());
        Frame frame = reader.nextTypelessFrame();
        assertFalse(frame.typed());

        var payload = frame.payloadReader();
        assertEquals(196608, payload.readInt());
        assertEquals("user", payload.readCString());
        assertEquals("postgres", payload.readCString());
        assertEquals(0, payload.readByte());
    }

    @Test
    void writesMultipleMessagesBackToBack() {
        FrameWriter writer = new FrameWriter();
        writer.message((byte) 'A', b -> b.writeByte(1));
        writer.message((byte) 'B', b -> b.writeShort(0x0203));

        FrameReader reader = new FrameReader();
        reader.feed(writer.toByteArray());
        assertEquals((byte) 'A', reader.nextTypedFrame().type());
        Frame second = reader.nextTypedFrame();
        assertEquals((byte) 'B', second.type());
        assertArrayEquals(new byte[] {2, 3}, second.payload());
    }

    @Test
    void staticFramedMatchesBuilder() {
        byte[] payload = {9, 8, 7};
        byte[] viaStatic = FrameWriter.framed((byte) 'X', payload);

        FrameWriter writer = new FrameWriter();
        writer.message((byte) 'X', b -> b.writeBytes(payload));
        assertArrayEquals(viaStatic, writer.toByteArray());
    }

    @Test
    void staticFramedTypelessMatchesBuilder() {
        byte[] payload = {0, 3, 0, 0};
        byte[] viaStatic = FrameWriter.framedTypeless(payload);

        FrameWriter writer = new FrameWriter();
        writer.typelessMessage(b -> b.writeBytes(payload));
        assertArrayEquals(viaStatic, writer.toByteArray());
    }

    @Test
    void endWithoutBeginFails() {
        FrameWriter writer = new FrameWriter();
        assertThrows(IllegalStateException.class, writer::endMessage);
    }

    @Test
    void beginWhileMessageOpenFails() {
        FrameWriter writer = new FrameWriter();
        writer.beginMessage((byte) 'Q');
        assertThrows(IllegalStateException.class, () -> writer.beginMessage((byte) 'P'));
    }

    @Test
    void resetClearsBufferAndOpenState() {
        FrameWriter writer = new FrameWriter();
        writer.beginMessage((byte) 'Q');
        writer.buffer().writeByte(1);
        writer.reset();
        assertEquals(0, writer.toByteArray().length);
        // After reset a fresh message can be opened again.
        writer.message((byte) 'S', b -> {});
        assertEquals(5, writer.toByteArray().length);
    }

    @Test
    void truncateToDropsBytesAfterTheMarkAndAbandonsAnOpenMessage() {
        FrameWriter writer = new FrameWriter();
        writer.message((byte) 'S', b -> {});
        byte[] firstOnly = writer.toByteArray();
        int mark = writer.buffer().length();

        // A message whose body encode throws midway leaves the frame open; truncateTo must roll the
        // bytes back to the mark and clear the open state so the next message can begin (ADR-0019).
        writer.beginMessage((byte) 'B');
        writer.buffer().writeInt(42);
        writer.truncateTo(mark);
        assertArrayEquals(firstOnly, writer.toByteArray());

        writer.message((byte) 'X', b -> {});
        assertEquals(mark + 5, writer.buffer().length());
    }
}
