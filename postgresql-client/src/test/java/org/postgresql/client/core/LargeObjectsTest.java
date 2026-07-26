package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** The binary int4/int8 argument/result encoding used by the {@code lo_*} fastpath calls. */
class LargeObjectsTest {

    @Test
    void int4RoundTrips() {
        for (int value : new int[] {0, 1, -1, 42, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            assertEquals(value, LargeObjects.toInt4(LargeObjects.int4(value)));
        }
        assertArrayEquals(new byte[] {0, 0, 0, 1}, LargeObjects.int4(1));
    }

    @Test
    void int8RoundTrips() {
        // Includes positions past 2 GB, which the int4 form cannot carry (analysis-005 F4).
        for (long value : new long[] {0L, 1L, -1L, 3_000_000_000L, Long.MAX_VALUE, Long.MIN_VALUE}) {
            assertEquals(value, LargeObjects.toInt8(LargeObjects.int8(value)));
        }
        assertArrayEquals(new byte[] {0, 0, 0, 0, 0, 0, 0, 1}, LargeObjects.int8(1L));
    }

    @Test
    void toInt8RejectsWrongLength() {
        assertThrows(PgException.class, () -> LargeObjects.toInt8(new byte[4]));
    }

    @Test
    void toInt4RejectsWrongLength() {
        assertThrows(PgException.class, () -> LargeObjects.toInt4(new byte[8]));
    }

    /**
     * A null result means the server answered the fastpath call with a -1 length, which none of the
     * {@code lo_*} functions may do. It is rejected before decoding, with the function named, rather
     * than surfacing as "expected a 4-byte result, got null" from the length check.
     */
    @Test
    void requiredRejectsAnAbsentResult() {
        PgException e = assertThrows(PgConnectionException.class, () -> LargeObjects.required(null, "lo_tell"));
        assertEquals("lo_tell returned no result", e.getMessage());
    }

    @Test
    void requiredPassesAPresentResult() {
        byte[] result = new byte[] {0, 0, 0, 7};
        assertArrayEquals(result, LargeObjects.required(result, "lo_tell"));
    }
}
