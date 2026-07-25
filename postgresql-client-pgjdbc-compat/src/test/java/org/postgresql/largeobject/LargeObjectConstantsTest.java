package org.postgresql.largeobject;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Guards the pgjdbc-identical large-object mode and seek constants (N4.3). These must match pgjdbc
 * exactly so ported code that passes {@code LargeObjectManager.READ} etc. behaves identically; they
 * also line up with the core {@code lo_*} open modes.
 */
class LargeObjectConstantsTest {

    @Test
    void openModeConstantsMatchPgjdbc() {
        assertEquals(0x00040000, LargeObjectManager.READ);
        assertEquals(0x00020000, LargeObjectManager.WRITE);
        assertEquals(0x00060000, LargeObjectManager.READWRITE);
    }

    @Test
    void seekConstantsMatchPgjdbc() {
        assertEquals(0, LargeObject.SEEK_SET);
        assertEquals(1, LargeObject.SEEK_CUR);
        assertEquals(2, LargeObject.SEEK_END);
    }
}
