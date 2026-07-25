package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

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
