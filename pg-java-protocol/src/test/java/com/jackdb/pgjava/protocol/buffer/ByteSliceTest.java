package com.jackdb.pgjava.protocol.buffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ByteSliceTest {

    @Test
    void exposesRegionWithoutCopying() {
        byte[] backing = {1, 2, 3, 4, 5};
        ByteSlice slice = new ByteSlice(backing, 1, 3);
        assertEquals(backing, slice.array());
        assertEquals(2, slice.at(0));
        assertEquals(4, slice.at(2));
    }

    @Test
    void toByteArrayCopiesOutTheRegion() {
        byte[] backing = {1, 2, 3, 4, 5};
        ByteSlice slice = new ByteSlice(backing, 1, 3);
        byte[] copy = slice.toByteArray();
        assertArrayEquals(new byte[] {2, 3, 4}, copy);

        backing[1] = 99; // mutating the backing array must not affect the copy
        assertArrayEquals(new byte[] {2, 3, 4}, copy);
    }

    @Test
    void rejectsOutOfBoundsConstruction() {
        assertThrows(IndexOutOfBoundsException.class, () -> new ByteSlice(new byte[3], 2, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> new ByteSlice(new byte[3], -1, 1));
    }

    @Test
    void atRejectsOutOfRangeIndex() {
        ByteSlice slice = new ByteSlice(new byte[] {1, 2, 3}, 0, 2);
        assertThrows(IndexOutOfBoundsException.class, () -> slice.at(2));
    }

    @Test
    void rejectsNullArray() {
        assertThrows(NullPointerException.class, () -> new ByteSlice(null, 0, 0));
    }
}
