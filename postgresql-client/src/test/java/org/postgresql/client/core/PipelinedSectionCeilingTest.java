package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The ceiling on an all-or-nothing section's buffered bytes (audit R4). A multi-statement batch
 * commits or rolls back as a unit, so it cannot flush a window early to make room; without a
 * ceiling the only outcome for an oversized batch is an OutOfMemoryError raised while the outbound
 * buffer doubles. The policy is a pure function of the heap, which is what is pinned here -- the
 * throw site itself needs more than half a gigabyte of bound parameters to reach.
 */
class PipelinedSectionCeilingTest {

    private static final long MIB = 1024 * 1024;

    @Test
    void aSmallHeapGetsTheFloorNotAQuarterOfNothing() {
        // A quarter of a 128 MiB heap is 32 MiB, which would refuse batches that are not the
        // problem; the floor keeps small-heap behavior unsurprising.
        assertEquals(64 * MIB, PipelinedExchange.maxBufferedSectionBytes(128 * MIB));
        assertEquals(64 * MIB, PipelinedExchange.maxBufferedSectionBytes(16 * MIB));
    }

    @Test
    void aMidSizedHeapGetsAQuarterOfIt() {
        assertEquals(256 * MIB, PipelinedExchange.maxBufferedSectionBytes(1024 * MIB));
        assertEquals(128 * MIB, PipelinedExchange.maxBufferedSectionBytes(512 * MIB));
    }

    @Test
    void aLargeHeapIsCapped() {
        // The buffer doubles as it grows, so the peak is well past the ceiling, and the buffer's
        // own length is an int: a quarter of a 64 GiB heap is not a usable target.
        assertEquals(512 * MIB, PipelinedExchange.maxBufferedSectionBytes(64L * 1024 * MIB));
        assertEquals(512 * MIB, PipelinedExchange.maxBufferedSectionBytes(Long.MAX_VALUE));
    }

    @Test
    void theCeilingIsCheckedAgainstTheBufferedByteCount() {
        assertFalse(PipelinedExchange.exceedsSectionCeiling(0));
        assertFalse(PipelinedExchange.exceedsSectionCeiling(1024));
        // pendingBytes is an int, so this is as large as a section can physically get.
        assertTrue(PipelinedExchange.exceedsSectionCeiling(Integer.MAX_VALUE));
    }
}
