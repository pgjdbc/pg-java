package org.postgresql.client.protocol.buffer;

import java.util.Arrays;

/**
 * A view of a contiguous region of a backing {@code byte[]}, without copying. Used to expose field
 * values (for example {@code DataRow} columns) without materializing a fresh array per value.
 *
 * <p>The slice does not copy and does not defensively clone the backing array, so it is only valid
 * while that array is unchanged. Callers that need to retain the bytes beyond the lifetime of the
 * backing buffer must copy them out via {@link #toByteArray()} (this mirrors the transient-row
 * contract of ADR-0005).
 *
 * <p>A slice is re-pointable via {@link #set}: a hot decode path may hold one instance and re-aim it
 * at each column in turn, avoiding a per-value allocation. A slice handed to a decode call must
 * therefore not be retained past that call -- the same instance may be re-aimed at the next value.
 * The decoders copy out what they keep (numbers, {@code String}, {@code toByteArray()}), so reuse is
 * safe on the row-read path.
 */
public final class ByteSlice {

    private byte[] array;
    private int offset;
    private int length;

    public ByteSlice(byte[] array, int offset, int length) {
        set(array, offset, length);
    }

    /** Re-points this slice at {@code [offset, offset + length)} of {@code array} and returns it. */
    public ByteSlice set(byte[] array, int offset, int length) {
        if (array == null) {
            throw new NullPointerException("array");
        }
        if (offset < 0 || length < 0 || offset + length > array.length) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + " length=" + length + " arrayLength=" + array.length);
        }
        this.array = array;
        this.offset = offset;
        this.length = length;
        return this;
    }

    /** The backing array this slice views into. */
    public byte[] array() {
        return array;
    }

    /** The start offset of this slice within {@link #array()}. */
    public int offset() {
        return offset;
    }

    /** The length of this slice in bytes. */
    public int length() {
        return length;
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
