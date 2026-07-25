package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class ExtendedAckMessagesTest {

    @Test
    void completionAcksAreSingletons() {
        assertEquals(new ParseComplete(), ParseComplete.decode());
        assertEquals(new BindComplete(), BindComplete.decode());
        assertEquals(new CloseComplete(), CloseComplete.decode());
    }

    @Test
    void notificationResponseDecodesPidChannelPayload() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(4242);
        buf.writeCString("events");
        buf.writeCString("hello");
        NotificationResponse n = NotificationResponse.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(4242, n.processId());
        assertEquals("events", n.channel());
        assertEquals("hello", n.payload());
    }

    @Test
    void notificationResponseAllowsEmptyPayload() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(1);
        buf.writeCString("ch");
        buf.writeCString("");
        NotificationResponse n = NotificationResponse.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals("", n.payload());
    }

    @Test
    void negotiateProtocolVersionDecodesMinorAndOptions() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(0); // newest supported minor version
        buf.writeInt(2); // two unsupported options
        buf.writeCString("_pq_.option_a");
        buf.writeCString("_pq_.option_b");
        NegotiateProtocolVersion neg = NegotiateProtocolVersion.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(0, neg.newestMinorVersion());
        assertEquals(List.of("_pq_.option_a", "_pq_.option_b"), neg.unsupportedOptions());
    }

    @Test
    void negotiateProtocolVersionWithNoOptions() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(2);
        buf.writeInt(0);
        NegotiateProtocolVersion neg = NegotiateProtocolVersion.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(2, neg.newestMinorVersion());
        assertTrue(neg.unsupportedOptions().isEmpty());
    }

    @Test
    void negotiateProtocolVersionRejectsNegativeCount() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(0);
        buf.writeInt(-1);
        assertThrows(
                ProtocolException.class, () -> NegotiateProtocolVersion.decode(new PgReadBuffer(buf.toByteArray())));
    }
}
