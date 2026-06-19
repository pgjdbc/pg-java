package com.jackdb.pgjava.protocol.buffer;

import java.util.Arrays;

/**
 * An immutable view of a contiguous region of a backing {@code byte[]}, without
 * copying. Used to expose field values (for example {@code DataRow} columns)
 * without materializing a fresh array per value.
 *
 * <p>The slice does not copy and does not defensively clone the backing array, so
 * it is only valid while that array is unchanged. Callers that need to retain the
 * bytes beyond the lifetime of the backing buffer must copy them out via
 * {@link #toByteArray()} (this mirrors the transient-row contract of ADR-0005).
 */
public record ByteSlice(byte[] array, int offset, int length) {

    public ByteSlice {
        if (array == null) {
            throw new NullPointerException("array");
        }
        if (offset < 0 || length < 0 || offset + length > array.length) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + " length=" + length + " arrayLength=" + array.length);
        }
    }

    /** Returns the byte at {@code index} within this slice (0-based). */
    public byte at(int index) {
        if (index < 0 || index >= length) {
            throw new IndexOutOfBoundsException("index=" + index + " length=" + length);
        }
        return array[offset + index];
    }

    /** Returns a fresh {@code byte[]} containing a copy of this slice's bytes. */
    public byte[] toByteArray() {
        return Arrays.copyOfRange(array, offset, offset + length);
    }
}
