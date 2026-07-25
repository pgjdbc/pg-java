package org.postgresql.client.protocol.buffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;

class PgReadBufferTest {

    @Test
    void readsIntegersBigEndian() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07});
        assertEquals(0x01, buf.readByte());
        assertEquals(0x0203, buf.readShort());
        assertEquals(0x04050607, buf.readInt());
        assertFalse(buf.hasRemaining());
    }

    @Test
    void readsUnsignedValues() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFE});
        assertEquals(255, buf.readUnsignedByte());
        assertEquals(0xFFFE, buf.readUnsignedShort());
    }

    @Test
    void readShortIsSignedButUnsignedAccessorIsNot() {
        PgReadBuffer signed = new PgReadBuffer(new byte[] {(byte) 0xFF, (byte) 0xFF});
        assertEquals((short) -1, signed.readShort());

        PgReadBuffer unsigned = new PgReadBuffer(new byte[] {(byte) 0xFF, (byte) 0xFF});
        assertEquals(65535, unsigned.readUnsignedShort());
    }

    @Test
    void readBytesCopiesAndAdvances() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {10, 20, 30, 40});
        assertArrayEquals(new byte[] {10, 20}, buf.readBytes(2));
        assertEquals(2, buf.remaining());
        assertArrayEquals(new byte[] {30, 40}, buf.readBytes(2));
    }

    @Test
    void readSliceIsZeroCopyView() {
        byte[] backing = {1, 2, 3, 4, 5};
        PgReadBuffer buf = new PgReadBuffer(backing);
        buf.skip(1);
        ByteSlice slice = buf.readSlice(3);
        assertEquals(backing, slice.array());
        assertEquals(1, slice.offset());
        assertEquals(3, slice.length());
        assertArrayEquals(new byte[] {2, 3, 4}, slice.toByteArray());
        assertEquals(1, buf.remaining());
    }

    @Test
    void readCStringStopsAtNul() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {'a', 'b', 'c', 0, 'd'});
        assertEquals("abc", buf.readCString());
        assertEquals('d', buf.readByte());
    }

    @Test
    void readCStringBytesStopsAtNul() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {'x', 'y', 0});
        assertArrayEquals(new byte[] {'x', 'y'}, buf.readCStringBytes());
        assertFalse(buf.hasRemaining());
    }

    @Test
    void emptyCStringIsAllowed() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {0, 'z'});
        assertEquals("", buf.readCString());
        assertEquals('z', buf.readByte());
    }

    @Test
    void resetRepointsAtANewRegionAndRewinds() {
        // Task 2: one cursor is reused across messages by re-pointing it, rather than allocating a fresh
        // PgReadBuffer each time.
        PgReadBuffer buf = new PgReadBuffer(new byte[] {9, 9, 9, 9});
        buf.readShort(); // advance the position

        byte[] backing = {0, 0, 1, 2, 3, 0};
        buf.reset(backing, 2, 3);
        assertEquals(3, buf.remaining());
        assertEquals(0x0102, buf.readShort());
        assertEquals(3, buf.readByte());
        assertFalse(buf.hasRemaining());
    }

    @Test
    void consumeCStringIfEqualsConsumesOnExactMatch() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {'a', 'b', 'c', 0, 'd'});
        assertTrue(buf.consumeCStringIfEquals("abc".getBytes(StandardCharsets.UTF_8)));
        assertEquals('d', buf.readByte());
    }

    @Test
    void consumeCStringIfEqualsLeavesCursorOnMismatch() {
        // A shorter expected value whose bytes are a prefix must not match (the following byte is not
        // the NUL), and the cursor must not move so the caller can try another candidate or readCString.
        PgReadBuffer buf = new PgReadBuffer(new byte[] {'a', 'b', 'c', 0});
        assertFalse(buf.consumeCStringIfEquals("ab".getBytes(StandardCharsets.UTF_8)));
        assertFalse(buf.consumeCStringIfEquals("abcd".getBytes(StandardCharsets.UTF_8)));
        assertFalse(buf.consumeCStringIfEquals("xyz".getBytes(StandardCharsets.UTF_8)));
        assertEquals("abc", buf.readCString());
    }

    @Test
    void consumeCStringIfEqualsMatchesEmptyString() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {0, 'z'});
        assertTrue(buf.consumeCStringIfEquals(new byte[0]));
        assertEquals('z', buf.readByte());
    }

    @Test
    void underflowThrowsProtocolException() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {1, 2});
        assertThrows(ProtocolException.class, buf::readInt);
    }

    @Test
    void unterminatedCStringThrowsProtocolException() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {'a', 'b'});
        assertThrows(ProtocolException.class, buf::readCString);
    }

    @Test
    void honorsOffsetAndLengthWindow() {
        byte[] backing = {99, 0x01, 0x02, 99};
        PgReadBuffer buf = new PgReadBuffer(backing, 1, 2);
        assertEquals(2, buf.remaining());
        assertEquals(0x0102, buf.readShort());
        assertFalse(buf.hasRemaining());
        assertThrows(ProtocolException.class, buf::readByte);
    }

    @Test
    void rejectsWindowWhenOffsetAndLengthOverflow() {
        IndexOutOfBoundsException ex = assertThrows(
                IndexOutOfBoundsException.class, () -> new PgReadBuffer(new byte[1], Integer.MAX_VALUE, 1));

        assertTrue(ex.getMessage().contains("offset=" + Integer.MAX_VALUE));
    }

    @Test
    void skipAdvancesPosition() {
        PgReadBuffer buf = new PgReadBuffer(new byte[] {1, 2, 3, 4});
        buf.skip(3);
        assertEquals(4, buf.readByte());
        assertTrue(buf.position() == 4);
    }
}
