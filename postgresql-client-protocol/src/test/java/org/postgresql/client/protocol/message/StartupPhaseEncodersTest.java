package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

class StartupPhaseEncodersTest {

    private static Frame readTypeless(byte[] bytes) {
        FrameReader reader = new FrameReader();
        reader.feed(bytes);
        return reader.nextTypelessFrame();
    }

    @Test
    void startupMessageEncodesVersionAndParameters() {
        StartupMessage startup = new StartupMessage(
                ProtocolConstants.PROTOCOL_3_0,
                List.of(
                        new StartupMessage.Parameter("user", "postgres"),
                        new StartupMessage.Parameter("database", "appdb"),
                        new StartupMessage.Parameter("client_encoding", "UTF8")));

        Frame frame = readTypeless(startup.toByteArray());
        assertFalse(frame.typed());

        PgReadBuffer payload = frame.payloadReader();
        assertEquals(ProtocolConstants.PROTOCOL_3_0, payload.readInt());
        assertEquals("user", payload.readCString());
        assertEquals("postgres", payload.readCString());
        assertEquals("database", payload.readCString());
        assertEquals("appdb", payload.readCString());
        assertEquals("client_encoding", payload.readCString());
        assertEquals("UTF8", payload.readCString());
        assertEquals(0, payload.readByte()); // terminator
        assertFalse(payload.hasRemaining());
    }

    @Test
    void passwordMessageWritesNullTerminatedPassword() {
        // 'p' + int32 length (4 + payload) + password bytes + NUL terminator.
        byte[] bytes = new PasswordMessage(new byte[] {'a', 'b'}).toByteArray();
        assertArrayEquals(new byte[] {'p', 0, 0, 0, 7, 'a', 'b', 0}, bytes);
    }

    @Test
    void passwordMessageRejectsEmbeddedNul() {
        // An embedded NUL would silently truncate the password on the wire (the server reads only up
        // to the first NUL); reject it like every other C-string field (analysis-013 F14).
        PasswordMessage message = new PasswordMessage(new byte[] {'a', 0, 'b'});
        assertThrows(IllegalArgumentException.class, message::toByteArray);
    }

    @Test
    void startupMessageWithNoParametersIsJustVersionAndTerminator() {
        StartupMessage startup = new StartupMessage(ProtocolConstants.PROTOCOL_3_2, List.of());
        byte[] bytes = startup.toByteArray();
        // 4 length + 4 version + 1 terminator = 9 bytes total.
        assertEquals(9, bytes.length);

        PgReadBuffer payload = readTypeless(bytes).payloadReader();
        assertEquals(ProtocolConstants.PROTOCOL_3_2, payload.readInt());
        assertEquals(0, payload.readByte());
    }

    @Test
    void sslRequestIsEightBytesWithTheRequestCode() {
        byte[] bytes = SSLRequest.instance().toByteArray();
        assertEquals(8, bytes.length);
        PgReadBuffer payload = readTypeless(bytes).payloadReader();
        assertEquals(ProtocolConstants.SSL_REQUEST_CODE, payload.readInt());
    }

    @Test
    void cancelRequestWithFixedFourByteSecret() {
        byte[] secret = {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF};
        CancelRequest cancel = new CancelRequest(4242, secret);

        PgReadBuffer payload = readTypeless(cancel.toByteArray()).payloadReader();
        assertEquals(ProtocolConstants.CANCEL_REQUEST_CODE, payload.readInt());
        assertEquals(4242, payload.readInt());
        assertArrayEquals(secret, payload.readBytes(payload.remaining()));
    }

    @Test
    void cancelRequestEmitsVariableLengthSecretUnchanged() {
        byte[] secret = new byte[40];
        for (int i = 0; i < secret.length; i++) {
            secret[i] = (byte) (i * 3 + 1);
        }
        CancelRequest cancel = new CancelRequest(7, secret);

        PgReadBuffer payload = readTypeless(cancel.toByteArray()).payloadReader();
        assertEquals(ProtocolConstants.CANCEL_REQUEST_CODE, payload.readInt());
        assertEquals(7, payload.readInt());
        assertArrayEquals(secret, payload.readBytes(payload.remaining()));
    }
}
