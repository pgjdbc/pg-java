package org.postgresql.client.protocol.buffer;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * A growable, big-endian write buffer for assembling PostgreSQL frontend messages.
 *
 * <p>All multi-byte integers are written in network byte order (big-endian), as the
 * protocol requires. The buffer grows automatically as bytes are appended and can be
 * {@link #reset() reset} for reuse across messages on a connection (ADR-0008).
 *
 * <p>Length prefixes are written by {@link #reserveInt() reserving} four bytes,
 * appending the body, then {@link #setInt(int, int) back-filling} the reserved slot
 * with the now-known length.
 *
 * <p>Not thread-safe: a buffer is used by a single connection from a single thread
 * at a time (the connection-busy contract, ADR-0005).
 */
public final class PgWriteBuffer {

    /** Default initial capacity; large enough for most startup and query messages. */
    public static final int DEFAULT_INITIAL_CAPACITY = 256;

    /** Capacity above which {@link #reset()} releases the oversized buffer instead of keeping it. */
    private static final int SHRINK_THRESHOLD = 1 << 20;

    /** Capacity a shrunk buffer is reset to; comfortably above most frontend messages. */
    private static final int SHRINK_TO_CAPACITY = 64 * 1024;

    private byte[] array;
    private int length;

    public PgWriteBuffer() {
        this(DEFAULT_INITIAL_CAPACITY);
    }

    public PgWriteBuffer(int initialCapacity) {
        if (initialCapacity < 0) {
            throw new IllegalArgumentException("initialCapacity must be >= 0: " + initialCapacity);
        }
        this.array = new byte[initialCapacity];
        this.length = 0;
    }

    /** Number of bytes written so far. */
    public int length() {
        return length;
    }

    /** The current backing-array capacity in bytes (for tests and diagnostics). */
    public int capacity() {
        return array.length;
    }

    /**
     * Discards all written bytes so the buffer can be reused. Capacity is retained for reuse, except
     * that a buffer grown past {@link #SHRINK_THRESHOLD} by one large message (e.g. a big Bind or COPY
     * chunk) is released back down so it does not pin its capacity for the connection's life (ADR-0008,
     * A7-F7). The drained bytes must already be consumed (the {@link #drainTo} contract).
     */
    public void reset() {
        length = 0;
        if (array.length > SHRINK_THRESHOLD) {
            array = new byte[SHRINK_TO_CAPACITY];
        }
    }

    /**
     * Zeroes the backing array through its full capacity and resets the length. Unlike {@link #reset},
     * which only drops the length and leaves the bytes readable, this scrubs sensitive material (an
     * auth secret encoded into a {@code PasswordMessage}/SASL response) from the reusable per-connection
     * buffer once it has been flushed, so it does not linger for the connection's life (ADR-0010).
     */
    public void zeroize() {
        java.util.Arrays.fill(array, (byte) 0);
        length = 0;
    }

    /**
     * Rolls the written length back to {@code mark} (a value previously observed via
     * {@link #length()}), discarding everything appended after it. Capacity and the discarded bytes
     * are retained exactly as after {@link #reset()}; use {@link #zeroize()} for sensitive material.
     * Lets a caller that appends speculatively (a pipelined message whose encode fails midway,
     * ADR-0019) drop only its own bytes instead of the whole buffer.
     */
    public void truncate(int mark) {
        if (mark < 0 || mark > length) {
            throw new IndexOutOfBoundsException("mark=" + mark + " length=" + length);
        }
        length = mark;
    }

    public PgWriteBuffer writeByte(int b) {
        ensureCapacity(1);
        array[length++] = (byte) b;
        return this;
    }

    /** Writes a 16-bit value in big-endian order (the low 16 bits of {@code v}). */
    public PgWriteBuffer writeShort(int v) {
        ensureCapacity(2);
        array[length++] = (byte) (v >>> 8);
        array[length++] = (byte) v;
        return this;
    }

    /** Writes a 32-bit value in big-endian order. */
    public PgWriteBuffer writeInt(int v) {
        ensureCapacity(4);
        array[length++] = (byte) (v >>> 24);
        array[length++] = (byte) (v >>> 16);
        array[length++] = (byte) (v >>> 8);
        array[length++] = (byte) v;
        return this;
    }

    public PgWriteBuffer writeBytes(byte[] src) {
        return writeBytes(src, 0, src.length);
    }

    public PgWriteBuffer writeBytes(byte[] src, int offset, int len) {
        // Compare as (len > src.length - offset) so a large offset+len cannot overflow int and slip
        // past the check (analysis-013 F14); offset/len are already known non-negative.
        if (offset < 0 || len < 0 || len > src.length - offset) {
            throw new IndexOutOfBoundsException("offset=" + offset + " len=" + len + " srcLength=" + src.length);
        }
        ensureCapacity(len);
        System.arraycopy(src, offset, array, length, len);
        length += len;
        return this;
    }

    /** Writes raw bytes with no terminator (a non-null-terminated string body). */
    public PgWriteBuffer writeString(String s) {
        return writeString(s, StandardCharsets.UTF_8);
    }

    /**
     * Writes {@code s} encoded in {@code charset}, with no length prefix and no terminator: the form
     * a {@code Bind} parameter value takes, where the length is back-filled into a reserved slot.
     *
     * <p>ASCII strings under an ASCII-compatible charset are copied char-by-char straight into the
     * buffer, so a text parameter costs no intermediate {@code byte[]} (the same trick
     * {@link #writeCString(String)} uses). Anything else rewinds and encodes through
     * {@code getBytes}.
     */
    public PgWriteBuffer writeString(String s, Charset charset) {
        if (charset != StandardCharsets.UTF_8 && charset != StandardCharsets.ISO_8859_1) {
            // A charset that need not agree with ASCII on the low 128 code points: encode wholesale.
            return writeBytes(s.getBytes(charset));
        }
        int len = s.length();
        ensureCapacity(len);
        int start = length;
        int mask = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            mask |= c;
            array[start + i] = (byte) c;
        }
        if (mask >= 0x80) {
            // Non-ASCII somewhere: the bytes written above are wrong, so re-encode the whole string.
            return writeBytes(s.getBytes(charset));
        }
        length = start + len;
        return this;
    }

    /**
     * Writes a null-terminated C string (UTF-8 bytes followed by a NUL byte). The
     * string must not contain an embedded NUL, which would truncate the field on
     * the wire.
     *
     * <p>ASCII strings (the common case: portal/statement names, most SQL and identifiers) are copied
     * char-by-char straight into the buffer, so no intermediate {@code byte[]} is allocated (task 4). A
     * non-ASCII character rewinds and falls back to the UTF-8 {@code getBytes} path.
     */
    public PgWriteBuffer writeCString(String s) {
        int start = length;
        int len = s.length();
        ensureCapacity(len + 1); // ASCII: len value bytes + the NUL terminator
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == 0) {
                throw new IllegalArgumentException("C string contains an embedded NUL at index " + i);
            }
            if (c >= 0x80) {
                // Non-ASCII: discard the ASCII prefix written so far and re-encode the whole string.
                length = start;
                return writeCString(s.getBytes(StandardCharsets.UTF_8));
            }
            array[length++] = (byte) c;
        }
        return writeByte(0);
    }

    /**
     * Writes the given bytes followed by a NUL terminator. The bytes must not
     * contain an embedded NUL.
     */
    public PgWriteBuffer writeCString(byte[] bytes) {
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                throw new IllegalArgumentException("C string contains an embedded NUL at index " + i);
            }
        }
        writeBytes(bytes);
        return writeByte(0);
    }

    /**
     * Reserves four bytes for a length prefix, writing a zero placeholder, and
     * returns the position of the reserved slot for a later {@link #setInt(int, int)}.
     */
    public int reserveInt() {
        int position = length;
        writeInt(0);
        return position;
    }

    /**
     * Overwrites a previously written 32-bit big-endian value at {@code position}
     * (typically a slot from {@link #reserveInt()}). Does not change the length.
     */
    public void setInt(int position, int value) {
        if (position < 0 || position + 4 > length) {
            throw new IndexOutOfBoundsException("position=" + position + " length=" + length);
        }
        array[position] = (byte) (value >>> 24);
        array[position + 1] = (byte) (value >>> 16);
        array[position + 2] = (byte) (value >>> 8);
        array[position + 3] = (byte) value;
    }

    /** Returns a copy of the written bytes (a fresh array of exactly {@link #length()}). */
    public byte[] toByteArray() {
        byte[] out = new byte[length];
        System.arraycopy(array, 0, out, 0, length);
        return out;
    }

    /**
     * A destination for a run of bytes, matching a transport's
     * {@code write(buffer, offset, length)}. Lets encoded bytes reach a sink without the
     * intermediate {@link #toByteArray()} copy.
     */
    @FunctionalInterface
    public interface Sink {
        void write(byte[] data, int offset, int length);
    }

    /**
     * Hands the written bytes to {@code sink} without copying: the sink sees the backing array
     * directly and must consume the bytes before this buffer is next written or {@link #reset()}.
     * Used by the wire channel to flush an encoded frame batch straight to the transport
     * (ADR-0008 buffer reuse).
     */
    public void drainTo(Sink sink) {
        sink.write(array, 0, length);
    }

    private void ensureCapacity(int additional) {
        long needed = (long) length + additional;
        if (needed <= array.length) {
            return;
        }
        if (needed > Integer.MAX_VALUE) {
            throw new IllegalStateException("write buffer would exceed Integer.MAX_VALUE bytes");
        }
        int newCapacity = Math.max(array.length, DEFAULT_INITIAL_CAPACITY);
        while (newCapacity < needed) {
            newCapacity = (int) Math.min((long) newCapacity * 2, Integer.MAX_VALUE);
        }
        byte[] grown = new byte[newCapacity];
        System.arraycopy(array, 0, grown, 0, length);
        array = grown;
    }
}
