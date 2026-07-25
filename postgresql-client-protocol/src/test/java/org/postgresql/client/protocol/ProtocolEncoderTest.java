package org.postgresql.client.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.corpus.WireCorpus;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;
import org.postgresql.client.protocol.message.Bind;
import org.postgresql.client.protocol.message.BindValues;
import org.postgresql.client.protocol.message.Describe;
import org.postgresql.client.protocol.message.Execute;
import org.postgresql.client.protocol.message.Parse;
import org.postgresql.client.protocol.message.Query;
import org.postgresql.client.protocol.message.Sync;

class ProtocolEncoderTest {

    @Test
    void encodesASingleMessageMatchingTheCorpus() {
        byte[] bytes = ProtocolEncoder.encode(new Query("SELECT 1"));
        assertArrayEquals(WireCorpus.loadHex("frontend/query-select1.hex"), bytes);
    }

    @Test
    void accumulatesAnExtendedQuerySequenceIntoOneBuffer() {
        ProtocolEncoder encoder = new ProtocolEncoder();
        encoder.writeAll(
                new Parse("", "SELECT $1::int4", new int[] {Oids.INT4}),
                new Bind("", "", new int[0], new byte[][] {{0, 0, 0, 1}}, new int[0]),
                Describe.portal(""),
                Execute.unlimited(""),
                Sync.instance());

        // The five messages must frame back out in order.
        FrameReader reader = new FrameReader();
        reader.feed(encoder.toByteArray());
        assertEquals((byte) 'P', next(reader).type());
        assertEquals((byte) 'B', next(reader).type());
        assertEquals((byte) 'D', next(reader).type());
        assertEquals((byte) 'E', next(reader).type());
        assertEquals((byte) 'S', next(reader).type());
        assertNull(reader.nextTypedFrame());
    }

    @Test
    void resetClearsBuffer() {
        ProtocolEncoder encoder = new ProtocolEncoder();
        encoder.write(new Query("SELECT 1"));
        encoder.reset();
        assertEquals(0, encoder.toByteArray().length);
    }

    @Test
    void truncateToDropsAHalfEncodedMessageAndKeepsEarlierOnes() {
        // A Bind whose value encode throws midway leaves partial bytes and an open frame behind
        // (the write-through path); truncateTo must roll back exactly to the mark so earlier queued
        // messages survive and encoding can continue (ADR-0019 queue-time atomicity).
        ProtocolEncoder encoder = new ProtocolEncoder();
        encoder.write(new Parse("", "SELECT 1", new int[0]));
        int mark = encoder.pendingBytes();

        BindValues failing = new BindValues() {
            @Override
            public int count() {
                return 1;
            }

            @Override
            public void writeValue(int index, PgWriteBuffer buf) {
                buf.writeInt(7); // partial value bytes, then the codec fails
                throw new IllegalStateException("encode failure");
            }
        };
        assertThrows(
                IllegalStateException.class, () -> encoder.write(new Bind("", "", new int[0], failing, new int[0])));
        assertTrue(encoder.pendingBytes() > mark, "the half-encoded Bind should have left bytes behind");

        encoder.truncateTo(mark);
        encoder.write(Sync.instance());

        FrameReader reader = new FrameReader();
        reader.feed(encoder.toByteArray());
        assertEquals((byte) 'P', next(reader).type());
        assertEquals((byte) 'S', next(reader).type());
        assertNull(reader.nextTypedFrame());
    }

    private static Frame next(FrameReader reader) {
        return reader.nextTypedFrame();
    }
}
