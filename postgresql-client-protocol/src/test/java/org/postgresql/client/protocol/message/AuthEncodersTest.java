package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

class AuthEncodersTest {

    private static Frame readTyped(byte[] bytes) {
        FrameReader reader = new FrameReader();
        reader.feed(bytes);
        return reader.nextTypedFrame();
    }

    @Test
    void passwordMessageIsNullTerminatedString() {
        byte[] password = "s3cret".getBytes(StandardCharsets.UTF_8);
        Frame frame = readTyped(new PasswordMessage(password).toByteArray());
        assertEquals(MessageType.Frontend.PASSWORD, frame.type());

        PgReadBuffer payload = frame.payloadReader();
        assertEquals("s3cret", payload.readCString());
        assertFalse(payload.hasRemaining());
    }

    @Test
    void saslInitialResponseWithResponse() {
        byte[] clientFirst = "n,,n=user,r=nonce".getBytes(StandardCharsets.UTF_8);
        SASLInitialResponse msg = new SASLInitialResponse("SCRAM-SHA-256", clientFirst);

        PgReadBuffer payload = readTyped(msg.toByteArray()).payloadReader();
        assertEquals("SCRAM-SHA-256", payload.readCString());
        assertEquals(clientFirst.length, payload.readInt());
        assertArrayEquals(clientFirst, payload.readBytes(clientFirst.length));
        assertFalse(payload.hasRemaining());
    }

    @Test
    void saslInitialResponseWithoutResponseEncodesMinusOne() {
        SASLInitialResponse msg = new SASLInitialResponse("SCRAM-SHA-256-PLUS", null);
        PgReadBuffer payload = readTyped(msg.toByteArray()).payloadReader();
        assertEquals("SCRAM-SHA-256-PLUS", payload.readCString());
        assertEquals(-1, payload.readInt());
        assertFalse(payload.hasRemaining());
    }

    @Test
    void saslResponseIsRawData() {
        byte[] data = "c=biws,r=nonce,p=proof".getBytes(StandardCharsets.UTF_8);
        Frame frame = readTyped(new SASLResponse(data).toByteArray());
        assertEquals(MessageType.Frontend.PASSWORD, frame.type());
        assertArrayEquals(data, frame.payload());
    }
}
