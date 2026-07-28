package org.postgresql.client.protocol.buffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class PgWriteBufferTest {

    @Test
    void writesIntegersBigEndian() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte(0x01);
        buf.writeShort(0x0203);
        buf.writeInt(0x04050607);

        assertArrayEquals(new byte[] {0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07}, buf.toByteArray());
        assertEquals(7, buf.length());
    }

    @Test
    void writeByteKeepsOnlyLowEightBits() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte(0x1FF);
        assertArrayEquals(new byte[] {(byte) 0xFF}, buf.toByteArray());
    }

    @Test
    void writeShortKeepsOnlyLowSixteenBits() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(0xABCDE);
        assertArrayEquals(new byte[] {(byte) 0xBC, (byte) 0xDE}, buf.toByteArray());
    }

    @Test
    void writeCStringAppendsNulTerminator() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeCString("hi");
        assertArrayEquals(new byte[] {'h', 'i', 0}, buf.toByteArray());
    }

    @Test
    void truncateRollsBackToTheMarkAndResumesWritingThere() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(0x01020304);
        int mark = buf.length();
        buf.writeCString("dropped");

        buf.truncate(mark);
        assertEquals(mark, buf.length());
        assertArrayEquals(new byte[] {0x01, 0x02, 0x03, 0x04}, buf.toByteArray());

        buf.writeByte(0x05);
        assertArrayEquals(new byte[] {0x01, 0x02, 0x03, 0x04, 0x05}, buf.toByteArray());
    }

    @Test
    void truncateRejectsAMarkOutsideTheWrittenRange() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(1);
        assertThrows(IndexOutOfBoundsException.class, () -> buf.truncate(5));
        assertThrows(IndexOutOfBoundsException.class, () -> buf.truncate(-1));
    }

    @Test
    void writeCStringEncodesUtf8() {
        // U+00E9 (e with acute) encodes to two UTF-8 bytes; the source stays ASCII.
        String accented = "caf" + (char) 0x00E9;
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeCString(accented);

        byte[] expectedBody = accented.getBytes(StandardCharsets.UTF_8);
        assertEquals(expectedBody.length + 1, buf.length());

        byte[] out = buf.toByteArray();
        assertArrayEquals(expectedBody, Arrays.copyOf(out, expectedBody.length));
        assertEquals(0, out[out.length - 1]);
    }

    @Test
    void writeCStringNonAsciiFallbackDoesNotCorruptPrecedingContent() {
        // Task 4a: a mixed string writes its ASCII prefix on the fast path, then hits a non-ASCII char
        // (U+20AC, euro sign) and must rewind that prefix and re-encode the whole string as UTF-8 --
        // without disturbing bytes already in the buffer before this writeCString call.
        String mixed = "ab" + (char) 0x20AC + "cd";
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte('X');
        buf.writeCString(mixed);

        byte[] body = mixed.getBytes(StandardCharsets.UTF_8);
        byte[] expected = new byte[1 + body.length + 1];
        expected[0] = 'X';
        System.arraycopy(body, 0, expected, 1, body.length);
        // last byte stays 0 (the NUL terminator)
        assertArrayEquals(expected, buf.toByteArray());
    }

    @Test
    void writeStringHasNoTerminator() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeString("hi");
        assertArrayEquals(new byte[] {'h', 'i'}, buf.toByteArray());
    }

    @Test
    void writeStringInACharsetMatchesGetBytes() {
        // The ASCII fast path must produce exactly what getBytes would, for every charset it claims
        // to handle and for the fallback ones it does not. Includes the case the fast path has to
        // rewind: an ASCII prefix followed by a character it cannot write.
        String cafe = "caf" + (char) 0x00E9; // e with acute
        String japanese = "" + (char) 0x65E5 + (char) 0x672C + (char) 0x8A9E;
        String mixed = "a" + (char) 0x00E9 + "b" + (char) 0x65E5 + "c";
        String[] values = {"", "hi", "the quick brown fox", cafe, japanese, mixed};
        Charset[] charsets = {
            StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1, Charset.forName("EUC-JP"),
        };
        for (Charset charset : charsets) {
            for (String value : values) {
                if (!charset.newEncoder().canEncode(value)) {
                    continue;
                }
                PgWriteBuffer buf = new PgWriteBuffer();
                buf.writeString(value, charset);
                assertArrayEquals(value.getBytes(charset), buf.toByteArray(), charset + " / " + value);
            }
        }
    }

    @Test
    void writeStringAppendsAfterExistingContent() {
        // The rewind on a non-ASCII character must discard only this string's bytes, not the ones
        // already in the buffer, and the length must land where the caller expects.
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte('X');
        int lengthSlot = buf.reserveInt();
        String cafe = "caf" + (char) 0x00E9;
        buf.writeString(cafe, StandardCharsets.UTF_8);
        buf.setInt(lengthSlot, buf.length() - lengthSlot - 4);

        byte[] body = cafe.getBytes(StandardCharsets.UTF_8);
        assertEquals(1 + 4 + body.length, buf.length());
        byte[] written = buf.toByteArray();
        assertEquals('X', written[0]);
        assertEquals(body.length, written[4]); // the back-filled length, low byte
        assertArrayEquals(body, Arrays.copyOfRange(written, 5, written.length));
    }

    @Test
    void writeCStringRejectsEmbeddedNul() {
        PgWriteBuffer buf = new PgWriteBuffer();
        assertThrows(IllegalArgumentException.class, () -> buf.writeCString("a\0b"));
    }

    @Test
    void reserveAndBackfillLengthPrefix() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte('Q');
        int lenPos = buf.reserveInt();
        buf.writeCString("SELECT 1");
        // The length prefix covers itself plus the body, per the protocol convention.
        int payloadLen = buf.length() - lenPos;
        buf.setInt(lenPos, payloadLen);

        byte[] out = buf.toByteArray();
        assertEquals('Q', out[0]);
        int decoded = (out[1] & 0xFF) << 24 | (out[2] & 0xFF) << 16 | (out[3] & 0xFF) << 8 | (out[4] & 0xFF);
        assertEquals(payloadLen, decoded);
        assertEquals(4 + "SELECT 1".length() + 1, payloadLen);
    }

    @Test
    void setIntRejectsOutOfRangePosition() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(0);
        assertThrows(IndexOutOfBoundsException.class, () -> buf.setInt(1, 5));
    }

    @Test
    void growsBeyondInitialCapacity() {
        PgWriteBuffer buf = new PgWriteBuffer(4);
        byte[] data = new byte[1000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        buf.writeBytes(data);
        assertArrayEquals(data, buf.toByteArray());
        assertEquals(1000, buf.length());
    }

    @Test
    void resetClearsLengthButAllowsReuse() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(42);
        buf.reset();
        assertEquals(0, buf.length());
        buf.writeByte(7);
        assertArrayEquals(new byte[] {7}, buf.toByteArray());
    }

    @Test
    void resetKeepsSmallBufferCapacity() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(42);
        int before = buf.capacity();
        buf.reset();
        assertEquals(before, buf.capacity(), "a small buffer retains its capacity for reuse");
    }

    @Test
    void resetShrinksOversizedBuffer() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeBytes(new byte[1 << 21]); // 2 MiB grows the buffer past the 1 MiB shrink threshold
        assertTrue(buf.capacity() > (1 << 20), "the buffer grew for the large message");
        buf.reset();
        assertTrue(buf.capacity() <= 64 * 1024, "an oversized write buffer is released on reset (A7-F7)");
    }

    @Test
    void writeBytesRejectsBadRange() {
        PgWriteBuffer buf = new PgWriteBuffer();
        assertThrows(IndexOutOfBoundsException.class, () -> buf.writeBytes(new byte[2], 1, 5));
    }

    @Test
    void zeroizeScrubsTheBackingBytesUnlikeReset() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeBytes("s3cr3t".getBytes(StandardCharsets.UTF_8));

        // Capture the live backing array (drainTo hands it back without a copy).
        byte[][] backing = new byte[1][];
        buf.drainTo((data, offset, length) -> backing[0] = data);

        buf.zeroize();
        assertEquals(0, buf.length(), "zeroize resets the length");
        for (byte b : backing[0]) {
            assertEquals(0, b, "zeroize must scrub every byte of the reusable buffer (ADR-0010, F10)");
        }
        // The buffer stays usable after scrubbing.
        buf.writeByte(9);
        assertArrayEquals(new byte[] {9}, buf.toByteArray());
    }

    @Test
    void drainToHandsBackingBytesWithoutCopy() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(0x04050607);

        byte[][] seen = new byte[1][];
        int[] seenOffset = new int[1];
        int[] seenLength = new int[1];
        buf.drainTo((data, offset, length) -> {
            seen[0] = data;
            seenOffset[0] = offset;
            seenLength[0] = length;
        });

        assertEquals(0, seenOffset[0]);
        assertEquals(4, seenLength[0]);
        // The sink sees the buffer's own backing array (no defensive copy).
        assertArrayEquals(new byte[] {0x04, 0x05, 0x06, 0x07}, Arrays.copyOfRange(seen[0], 0, seenLength[0]));
    }
}
