package com.jackdb.pgjava.protocol.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import com.jackdb.pgjava.protocol.framing.Frame;
import com.jackdb.pgjava.protocol.framing.FrameReader;
import org.junit.jupiter.api.Test;

class QueryTest {

    @Test
    void encodesSqlAsCString() {
        FrameReader reader = new FrameReader();
        reader.feed(new Query("SELECT 1").toByteArray());
        Frame frame = reader.nextTypedFrame();

        assertEquals(MessageType.Frontend.QUERY, frame.type());
        PgReadBuffer payload = frame.payloadReader();
        assertEquals("SELECT 1", payload.readCString());
        assertFalse(payload.hasRemaining());
    }
}
