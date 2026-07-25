package org.postgresql.client.protocol.buffer;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.postgresql.client.protocol.ProtocolException;

/**
 * A bounded, big-endian read cursor over a {@code byte[]} region, for decoding
 * PostgreSQL backend messages.
 *
 * <p>Every read is bounds-checked against the buffer's limit; an attempt to read
 * past the end (a truncated or malformed message) throws {@link ProtocolException}
 * rather than {@link IndexOutOfBoundsException}, so the decode layer can treat it
 * as malformed input rather than a bug (ADR-0003 fuzzing, ADR-0008). The cursor
 * never allocates based on an unvalidated length: callers that read large blobs
 * are expected to have checked the length prefix against a size limit first
 * (ADR-0008, enforced at the framing layer).
 *
 * <p>Not thread-safe; single-threaded per use (ADR-0005).
 */
public final class PgReadBuffer {

    private byte[] array;
    private int limit;
    private int position;

    public PgReadBuffer(byte[] array) {
        this(array, 0, array.length);
    }

    public PgReadBuffer(byte[] array, int offset, int length) {
        reset(array, offset, length);
    }

    /**
     * Re-points this cursor at a new region and rewinds its position to the start, so one buffer can be
     * reused across messages instead of allocating a fresh {@link PgReadBuffer} each time (task 2). The
     * region is the reader's shared accumulation buffer, valid only until it is next fed more bytes.
     */
    public void reset(byte[] array, int offset, int length) {
        if (offset < 0 || length < 0 || offset > array.length - length) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + " length=" + length + " arrayLength=" + array.length);
        }
        this.array = array;
        this.position = offset;
        this.limit = offset + length;
    }

    /** Current read offset within the backing array. */
    public int position() {
        return position;
    }

    /**
     * The backing array this cursor reads from. Shared, not copied; the same transient-lifetime
     * contract as {@link #readSlice} applies (the array is only valid while unchanged, ADR-0005).
     */
    public byte[] array() {
        return array;
    }

    /** Number of unread bytes remaining before the limit. */
    public int remaining() {
        return limit - position;
    }

    public boolean hasRemaining() {
        return position < limit;
    }

    /** Reads one byte as a signed value (-128..127). */
    public byte readByte() {
        require(1);
        return array[position++];
    }

    /** Reads one byte as an unsigned value (0..255). */
    public int readUnsignedByte() {
        require(1);
        return array[position++] & 0xFF;
    }

    /** Reads a big-endian 16-bit signed value. */
    public short readShort() {
        require(2);
        int v = (array[position] & 0xFF) << 8 | (array[position + 1] & 0xFF);
        position += 2;
        return (short) v;
    }

    /** Reads a big-endian 16-bit unsigned value (0..65535). */
    public int readUnsignedShort() {
        return readShort() & 0xFFFF;
    }

    /** Reads a big-endian 32-bit signed value. */
    public int readInt() {
        require(4);
        int v = (array[position] & 0xFF) << 24
                | (array[position + 1] & 0xFF) << 16
                | (array[position + 2] & 0xFF) << 8
                | (array[position + 3] & 0xFF);
        position += 4;
        return v;
    }

    /** Reads {@code len} bytes into a fresh array. */
    public byte[] readBytes(int len) {
        if (len < 0) {
            throw new IllegalArgumentException("len must be >= 0: " + len);
        }
        require(len);
        byte[] out = Arrays.copyOfRange(array, position, position + len);
        position += len;
        return out;
    }

    /**
     * Returns a zero-copy {@link ByteSlice} view of the next {@code len} bytes and
     * advances past them. The slice references this buffer's backing array and is
     * only valid while that array is unchanged.
     */
    public ByteSlice readSlice(int len) {
        if (len < 0) {
            throw new IllegalArgumentException("len must be >= 0: " + len);
        }
        require(len);
        ByteSlice slice = new ByteSlice(array, position, len);
        position += len;
        return slice;
    }

    /** Skips {@code n} bytes without reading them. */
    public void skip(int n) {
        if (n < 0) {
            throw new IllegalArgumentException("n must be >= 0: " + n);
        }
        require(n);
        position += n;
    }

    /** Reads bytes up to (and consuming) the next NUL terminator. */
    public byte[] readCStringBytes() {
        int nul = indexOfNul();
        byte[] out = Arrays.copyOfRange(array, position, nul);
        position = nul + 1;
        return out;
    }

    /**
     * If the next NUL-terminated C string equals {@code expected} exactly (comparing raw bytes,
     * excluding the NUL), consumes it (including the NUL) and returns {@code true}; otherwise
     * leaves the cursor unchanged and returns {@code false}. Lets hot decoders match common fixed
     * tags against interned instances without allocating a {@code String} (task 9).
     */
    public boolean consumeCStringIfEquals(byte[] expected) {
        int end = position + expected.length;
        if (end >= limit || array[end] != 0) {
            return false;
        }
        if (!Arrays.equals(array, position, end, expected, 0, expected.length)) {
            return false;
        }
        position = end + 1;
        return true;
    }

    /** Reads a NUL-terminated C string, decoded as UTF-8. */
    public String readCString() {
        int nul = indexOfNul();
        String s = new String(array, position, nul - position, StandardCharsets.UTF_8);
        position = nul + 1;
        return s;
    }

    private int indexOfNul() {
        for (int i = position; i < limit; i++) {
            if (array[i] == 0) {
                return i;
            }
        }
        throw new ProtocolException("unterminated C string: no NUL before end of buffer");
    }

    private void require(int n) {
        if (n > remaining()) {
            throw new ProtocolException(
                    "buffer underflow: needed " + n + " byte(s) but only " + remaining() + " remaining");
        }
    }
}
