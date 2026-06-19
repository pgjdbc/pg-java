package com.jackdb.pgjava.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.jackdb.pgjava.protocol.corpus.WireCorpus;
import com.jackdb.pgjava.protocol.framing.Frame;
import com.jackdb.pgjava.protocol.framing.FrameReader;
import com.jackdb.pgjava.protocol.message.Bind;
import com.jackdb.pgjava.protocol.message.Describe;
import com.jackdb.pgjava.protocol.message.Execute;
import com.jackdb.pgjava.protocol.message.Parse;
import com.jackdb.pgjava.protocol.message.Query;
import com.jackdb.pgjava.protocol.message.Sync;
import org.junit.jupiter.api.Test;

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

    private static Frame next(FrameReader reader) {
        return reader.nextTypedFrame();
    }
}
