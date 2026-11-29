package org.postgresql.client.protocol.framing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;

class FrameReaderTest {

    /** Builds a typed frame: [type][int32 length = 4 + payload][payload]. */
    private static byte[] typedFrame(char type, byte[] payload) {
        int length = 4 + payload.length;
        byte[] out = new byte[1 + length];
        out[0] = (byte) type;
        out[1] = (byte) (length >>> 24);
        out[2] = (byte) (length >>> 16);
        out[3] = (byte) (length >>> 8);
        out[4] = (byte) length;
        System.arraycopy(payload, 0, out, 5, payload.length);
        return out;
    }

    private static byte[] typelessFrame(byte[] payload) {
        int length = 4 + payload.length;
        byte[] out = new byte[length];
        out[0] = (byte) (length >>> 24);
        out[1] = (byte) (length >>> 16);
        out[2] = (byte) (length >>> 8);
        out[3] = (byte) length;
        System.arraycopy(payload, 0, out, 4, payload.length);
        return out;
    }

    @Test
    void readsOneCompleteTypedFrame() {
        FrameReader reader = new FrameReader();
        reader.feed(typedFrame('Q', new byte[] {1, 2, 3}));

        Frame frame = reader.nextTypedFrame();
        assertTrue(frame.typed());
        assertEquals((byte) 'Q', frame.type());
        assertArrayEquals(new byte[] {1, 2, 3}, frame.payload());
        assertNull(reader.nextTypedFrame());
    }

    @Test
    void readsEmptyPayloadFrame() {
        FrameReader reader = new FrameReader();
        reader.feed(typedFrame('I', new byte[0]));
        Frame frame = reader.nextTypedFrame();
        assertEquals((byte) 'I', frame.type());
        assertEquals(0, frame.payloadLength());
    }

    @Test
    void reassemblesFrameFromFragmentedFeeds() {
        byte[] full = typedFrame('D', new byte[] {10, 20, 30, 40, 50});
        FrameReader reader = new FrameReader();

        // Feed one byte at a time; only the final byte completes the frame.
        for (int i = 0; i < full.length - 1; i++) {
            reader.feed(new byte[] {full[i]});
            assertNull(reader.nextTypedFrame());
        }
        reader.feed(new byte[] {full[full.length - 1]});

        Frame frame = reader.nextTypedFrame();
        assertEquals((byte) 'D', frame.type());
        assertArrayEquals(new byte[] {10, 20, 30, 40, 50}, frame.payload());
    }

    @Test
    void readsMultipleFramesFromOneFeed() {
        FrameReader reader = new FrameReader();
        byte[] a = typedFrame('A', new byte[] {1});
        byte[] b = typedFrame('B', new byte[] {2, 2});
        byte[] both = new byte[a.length + b.length];
        System.arraycopy(a, 0, both, 0, a.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        reader.feed(both);

        assertEquals((byte) 'A', reader.nextTypedFrame().type());
        Frame second = reader.nextTypedFrame();
        assertEquals((byte) 'B', second.type());
        assertArrayEquals(new byte[] {2, 2}, second.payload());
        assertNull(reader.nextTypedFrame());
    }

    @Test
    void nextTypedFrameReusedReturnsOneInstanceRepointedPerMessage() {
        // Task 2: the reused pull hands back the same Frame re-pointed to each message; a caller reads it
        // (and its payloadReader) before the next pull, which the decode hot path does.
        FrameReader reader = new FrameReader();
        byte[] a = typedFrame('A', new byte[] {1, 1});
        byte[] b = typedFrame('B', new byte[] {2, 2, 2});
        byte[] both = new byte[a.length + b.length];
        System.arraycopy(a, 0, both, 0, a.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        reader.feed(both);

        Frame first = reader.nextTypedFrameReused();
        assertEquals((byte) 'A', first.type());
        assertArrayEquals(new byte[] {1, 1}, first.payloadReader().readBytes(2));

        Frame second = reader.nextTypedFrameReused();
        assertSame(first, second, "the reused pull returns one instance");
        assertEquals((byte) 'B', second.type());
        assertArrayEquals(new byte[] {2, 2, 2}, second.payloadReader().readBytes(3));

        assertNull(reader.nextTypedFrameReused());
    }

    @Test
    void freshFramesAreDistinctInstances() {
        // Task 2: the allocating pull still returns an independent Frame each call, so a caller may hold
        // two at once (the reused pull does not).
        FrameReader reader = new FrameReader();
        byte[] a = typedFrame('A', new byte[] {1});
        byte[] b = typedFrame('B', new byte[] {2});
        byte[] both = new byte[a.length + b.length];
        System.arraycopy(a, 0, both, 0, a.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        reader.feed(both);

        Frame first = reader.nextTypedFrame();
        Frame second = reader.nextTypedFrame();
        assertNotSame(first, second);
        assertEquals((byte) 'A', first.type());
        assertEquals((byte) 'B', second.type());
    }

    @Test
    void reusesSharedBufferAcrossFramesForcingCompaction() {
        // Frame payloads are now views into the reader's shared accumulation buffer (no per-frame
        // copy). Consuming a frame and then feeding the next one must reuse/compact that buffer
        // without corrupting the newly assembled frame -- including when the second frame is fed in
        // fragments so the compaction happens mid-assembly.
        FrameReader reader = new FrameReader();

        // A large first frame pushes 'end' near the 8 KiB default capacity, so the next feed compacts.
        byte[] big = new byte[8000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) i;
        }
        reader.feed(typedFrame('A', big));
        Frame first = reader.nextTypedFrame();
        assertEquals(8000, first.payloadLength());
        // Valid within the synchronous-decode window, before any further feed.
        assertEquals((byte) 0, first.payload()[0]);

        // Feed the second frame in two fragments; the first fragment forces ensureWritable to
        // compact (start > 0, end near capacity), so the frame is assembled in the reused buffer.
        byte[] f2 = typedFrame('B', new byte[] {9, 8, 7, 6});
        reader.feed(f2, 0, 3);
        assertNull(reader.nextTypedFrame());
        reader.feed(f2, 3, f2.length - 3);

        Frame second = reader.nextTypedFrame();
        assertEquals((byte) 'B', second.type());
        assertArrayEquals(new byte[] {9, 8, 7, 6}, second.payload());
    }

    @Test
    void readsTypelessStartupFrame() {
        FrameReader reader = new FrameReader();
        reader.feed(typelessFrame(new byte[] {0, 3, 0, 0})); // e.g. a startup body

        Frame frame = reader.nextTypelessFrame();
        assertFalse(frame.typed());
        assertEquals(0, frame.type());
        assertArrayEquals(new byte[] {0, 3, 0, 0}, frame.payload());
    }

    @Test
    void returnsNullUntilHeaderComplete() {
        FrameReader reader = new FrameReader();
        reader.feed(new byte[] {'Q', 0, 0}); // only 3 of 5 header bytes
        assertNull(reader.nextTypedFrame());
    }

    @Test
    void rejectsLengthSmallerThanPrefix() {
        FrameReader reader = new FrameReader();
        // length field = 3, which is less than the mandatory 4.
        reader.feed(new byte[] {'Q', 0, 0, 0, 3});
        assertThrows(ProtocolException.class, reader::nextTypedFrame);
    }

    @Test
    void enforcesMaxMessageLengthBeforeReadingBody() {
        FrameReader reader = new FrameReader(10);
        // Declare length 20 but feed only the header; the limit must trip immediately.
        reader.feed(new byte[] {'Q', 0, 0, 0, 20});
        assertThrows(ProtocolException.class, reader::nextTypedFrame);
    }

    @Test
    void acceptsFrameAtTheMaxLengthLimit() {
        FrameReader reader = new FrameReader(8);
        reader.feed(typedFrame('Q', new byte[] {1, 2, 3, 4})); // length field = 8
        Frame frame = reader.nextTypedFrame();
        assertArrayEquals(new byte[] {1, 2, 3, 4}, frame.payload());
    }

    @Test
    void defaultCapIsNonZero() {
        assertTrue(FrameReader.DEFAULT_MAX_MESSAGE_LENGTH > 0, "default reader must be bounded, not unlimited");
    }

    @Test
    void defaultRejectsOverCapDeclaredLengthBeforeAllocating() {
        FrameReader reader = new FrameReader(); // default cap
        long over = FrameReader.DEFAULT_MAX_MESSAGE_LENGTH + 1; // still a valid int32 prefix
        reader.feed(new byte[] {'Q', (byte) (over >>> 24), (byte) (over >>> 16), (byte) (over >>> 8), (byte) over});
        assertThrows(ProtocolException.class, reader::nextTypedFrame);
    }

    @Test
    void defaultAcceptsTheLargestMessageAServerBuilds() {
        // A body under MaxAllocSize (0x3FFFFFFF) plus the four length bytes.
        assertEquals(0x3FFFFFFEL + 4, FrameReader.DEFAULT_MAX_MESSAGE_LENGTH);
    }

    @Test
    void growthStopsBelowTheJvmArrayLimit() {
        int limit = Integer.MAX_VALUE - 8;
        assertEquals(limit, FrameReader.grownCapacity(1 << 30, (1L << 30) + 32768));
        assertEquals(limit, FrameReader.grownCapacity(8192, limit));
        assertEquals(16384, FrameReader.grownCapacity(8192, 8193));
        assertThrows(ProtocolException.class, () -> FrameReader.grownCapacity(1 << 30, limit + 1L));
    }

    @Test
    void defaultAcceptsANormalFrame() {
        FrameReader reader = new FrameReader();
        reader.feed(typedFrame('Q', new byte[1000]));
        assertEquals(1000, reader.nextTypedFrame().payloadLength());
    }

    @Test
    void rejectsFeedRangeWhenOffsetAndLengthOverflow() {
        FrameReader reader = new FrameReader();
        IndexOutOfBoundsException ex =
                assertThrows(IndexOutOfBoundsException.class, () -> reader.feed(new byte[1], Integer.MAX_VALUE, 1));

        assertFalse(ex instanceof ArrayIndexOutOfBoundsException);
        assertTrue(ex.getMessage().contains("offset=" + Integer.MAX_VALUE));
    }

    @Test
    void availableReflectsUnconsumedBytes() {
        FrameReader reader = new FrameReader();
        byte[] frame = typedFrame('A', new byte[] {9});
        reader.feed(frame);
        assertEquals(frame.length, reader.available());
        reader.nextTypedFrame();
        assertEquals(0, reader.available());
    }

    @Test
    void rejectsNegativeMaxMessageLength() {
        assertThrows(IllegalArgumentException.class, () -> new FrameReader(-1));
    }

    @Test
    void shrinksOversizedBufferWhenIdle() {
        FrameReader reader = new FrameReader();
        reader.feed(typedFrame('D', new byte[1 << 21])); // 2 MiB payload grows the buffer past 1 MiB
        assertNotNull(reader.nextTypedFrame());
        assertEquals(0, reader.available(), "the large frame was fully consumed");
        assertTrue(reader.capacity() > (1 << 20), "the buffer grew for the large frame");

        reader.shrinkIfIdle();
        assertTrue(reader.capacity() <= 64 * 1024, "an idle oversized buffer is released back down (A7-F7)");
    }

    @Test
    void shrinkIfIdleKeepsSmallBuffer() {
        FrameReader reader = new FrameReader();
        reader.feed(typedFrame('Q', new byte[] {1, 2, 3}));
        assertNotNull(reader.nextTypedFrame());
        int before = reader.capacity();
        reader.shrinkIfIdle();
        assertEquals(before, reader.capacity(), "a buffer under the threshold is not reallocated");
    }

    @Test
    void shrinkIfIdleIsNoOpWithPendingBytes() {
        FrameReader reader = new FrameReader();
        // A large frame grows the buffer; trailing partial bytes of the next frame stay pending.
        byte[] big = typedFrame('D', new byte[1 << 21]);
        reader.feed(big);
        reader.feed(new byte[] {'B', 0, 0}); // 3 bytes of an incomplete next header
        assertNotNull(reader.nextTypedFrame());
        assertEquals(3, reader.available(), "the partial next frame is still buffered");

        int before = reader.capacity();
        reader.shrinkIfIdle();
        assertEquals(before, reader.capacity(), "must not reallocate while bytes are pending");
        assertEquals(3, reader.available(), "pending bytes are preserved");
    }

    @Test
    void rejectsTypedFrameWithOverflowingLengthUnderUnlimitedCap() {
        FrameReader reader = new FrameReader(FrameReader.UNLIMITED);
        // length = 0x7FFFFFFF; a typed frame's total 1 + 0x7FFFFFFF would wrap to Integer.MIN_VALUE.
        // Only the 5-byte header is fed: the reader must fail fast, never allocate a ~2 GiB payload.
        reader.feed(new byte[] {'Q', (byte) 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        assertThrows(ProtocolException.class, reader::nextTypedFrame);
    }

    @Test
    void acceptsTypedFrameJustBelowOverflowBoundaryAndWaits() {
        FrameReader reader = new FrameReader(FrameReader.UNLIMITED);
        // length = 0x7FFFFFFE -> total 0x7FFFFFFF, still representable; header only -> wait, no throw.
        reader.feed(new byte[] {'Q', (byte) 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFE});
        assertNull(reader.nextTypedFrame());
    }

    @Test
    void typelessFrameWithMaxLengthDoesNotOverflow() {
        FrameReader reader = new FrameReader(FrameReader.UNLIMITED);
        // Typeless adds 0, so 0x7FFFFFFF is representable and must not be wrongly rejected; wait.
        reader.feed(new byte[] {(byte) 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        assertNull(reader.nextTypelessFrame());
    }

    /** A {@link FrameReader.Filler} that hands out a fixed source in bounded chunks, like a socket. */
    private static final class ChunkFiller implements FrameReader.Filler {
        private final byte[] source;
        private final int maxPerCall;
        private int pos;
        private int calls;

        ChunkFiller(byte[] source, int maxPerCall) {
            this.source = source;
            this.maxPerCall = maxPerCall;
        }

        @Override
        public int fill(byte[] dst, int offset, int length) {
            calls++;
            if (pos >= source.length) {
                return -1; // end of stream
            }
            int n = Math.min(Math.min(length, maxPerCall), source.length - pos);
            System.arraycopy(source, pos, dst, offset, n);
            pos += n;
            return n;
        }
    }

    @Test
    void fillFromReadsFramesDirectlyIntoBuffer() {
        FrameReader reader = new FrameReader();
        ChunkFiller filler = new ChunkFiller(typedFrame('Q', new byte[] {1, 2, 3}), 8192);

        assertTrue(reader.fillFrom(filler) > 0);
        Frame frame = reader.nextTypedFrame();
        assertEquals((byte) 'Q', frame.type());
        assertArrayEquals(new byte[] {1, 2, 3}, frame.payload());
    }

    @Test
    void fillFromReassemblesFrameAcrossMultipleReads() {
        // A frame larger than the per-call chunk must span several fillFrom calls, exercising the
        // compact/grow path while reading straight into the buffer.
        byte[] payload = new byte[5000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) i;
        }
        FrameReader reader = new FrameReader();
        ChunkFiller filler = new ChunkFiller(typedFrame('D', payload), 512);

        Frame frame = null;
        while (frame == null) {
            assertTrue(reader.fillFrom(filler) >= 0, "should not hit EOF before the frame completes");
            frame = reader.nextTypedFrame();
        }
        assertEquals((byte) 'D', frame.type());
        assertArrayEquals(payload, frame.payload());
        assertTrue(filler.calls > 1, "a 5 KB frame in 512-byte chunks must take multiple reads");
    }

    @Test
    void fillFromOffersLargeWritableWindowSoOneReadPullsABigChunk() {
        // Two full frames plus change fit well beyond the 8 KiB default capacity; a single fillFrom
        // must offer a window large enough to pull them both in one read (few syscalls on bulk data).
        byte[] a = typedFrame('A', new byte[4000]);
        byte[] b = typedFrame('B', new byte[4000]);
        byte[] both = new byte[a.length + b.length];
        System.arraycopy(a, 0, both, 0, a.length);
        System.arraycopy(b, 0, both, a.length, b.length);

        FrameReader reader = new FrameReader();
        ChunkFiller filler = new ChunkFiller(both, Integer.MAX_VALUE);

        assertEquals(both.length, reader.fillFrom(filler), "the whole stream should be pulled in one read");
        assertEquals((byte) 'A', reader.nextTypedFrame().type());
        assertEquals((byte) 'B', reader.nextTypedFrame().type());
        assertEquals(1, filler.calls);
    }

    @Test
    void fillFromPropagatesEndOfStream() {
        FrameReader reader = new FrameReader();
        ChunkFiller empty = new ChunkFiller(new byte[0], 8192);
        assertTrue(reader.fillFrom(empty) < 0, "an exhausted filler must surface its negative EOF sentinel");
    }
}
