package org.postgresql.client.protocol.buffer;

/**
 * Big-endian integer reads over raw wire bytes: the one place the byte-shuffling lives, shared by
 * the codec base class, the binary row fast paths, and the large-object fastpath results (which
 * each used to hand-roll it). Callers validate lengths; these are pure bit assembly.
 */
public final class BinaryNumbers {

    private BinaryNumbers() {}

    /** Reads a big-endian unsigned 16-bit value at {@code offset}. */
    public static int uint16(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 8) | (bytes[offset + 1] & 0xFF);
    }

    /** Reads a big-endian signed 32-bit value at {@code offset}. */
    public static int int32(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    /** Reads a big-endian signed 64-bit value at {@code offset}. */
    public static long int64(byte[] bytes, int offset) {
        return ((long) int32(bytes, offset) << 32) | (int32(bytes, offset + 4) & 0xFFFF_FFFFL);
    }

    /** Reads a big-endian unsigned 16-bit value at {@code index} within the slice. */
    public static int uint16(ByteSlice value, int index) {
        return uint16(value.array(), value.offset() + index);
    }

    /** Reads a big-endian signed 32-bit value at {@code index} within the slice. */
    public static int int32(ByteSlice value, int index) {
        return int32(value.array(), value.offset() + index);
    }

    /** Reads a big-endian signed 64-bit value at {@code index} within the slice. */
    public static long int64(ByteSlice value, int index) {
        return int64(value.array(), value.offset() + index);
    }
}
