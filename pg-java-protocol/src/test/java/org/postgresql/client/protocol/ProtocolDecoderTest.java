package org.postgresql.client.protocol;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.corpus.WireCorpus;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;
import org.postgresql.client.protocol.framing.FrameWriter;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.postgresql.client.protocol.message.ReadyForQuery;

class ProtocolDecoderTest {

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    @Test
    void decodesAStreamOfCorpusMessagesInOrder() {
        byte[] stream = concat(
                WireCorpus.loadHex("backend/auth-ok.hex"),
                WireCorpus.loadHex("backend/parameter-status.hex"),
                WireCorpus.loadHex("backend/backend-key-data.hex"),
                WireCorpus.loadHex("backend/ready-for-query-idle.hex"));

        ProtocolDecoder decoder = new ProtocolDecoder();
        decoder.feed(stream);

        assertInstanceOf(AuthenticationRequest.Ok.class, decoder.next());
        assertInstanceOf(ParameterStatus.class, decoder.next());
        assertInstanceOf(BackendKeyData.class, decoder.next());
        assertInstanceOf(ReadyForQuery.class, decoder.next());
        assertNull(decoder.next());
    }

    @Test
    void decodesErrorResponseFromCorpus() {
        ProtocolDecoder decoder = new ProtocolDecoder();
        decoder.feed(WireCorpus.loadHex("backend/error-response.hex"));
        BackendMessage message = decoder.next();
        ErrorResponse error = assertInstanceOf(ErrorResponse.class, message);
        assertTrue(error.fields().message().contains("syntax error"));
    }

    @Test
    void toleratesFragmentedInput() {
        byte[] message = WireCorpus.loadHex("backend/parameter-status.hex");
        ProtocolDecoder decoder = new ProtocolDecoder();
        for (int i = 0; i < message.length - 1; i++) {
            decoder.feed(new byte[] {message[i]});
            assertNull(decoder.next());
        }
        decoder.feed(new byte[] {message[message.length - 1]});
        assertInstanceOf(ParameterStatus.class, decoder.next());
    }

    @Test
    void staticDecodeDispatchesASingleFrame() {
        FrameReader reader = new FrameReader();
        reader.feed(WireCorpus.loadHex("backend/ready-for-query-idle.hex"));
        Frame frame = reader.nextTypedFrame();
        assertInstanceOf(ReadyForQuery.class, ProtocolDecoder.decode(frame));
    }

    @Test
    void unknownTypeByteThrows() {
        // 'Q' (0x51) is a frontend tag and is not a valid backend message type.
        byte[] bogus = FrameWriter.framed((byte) 'Q', new byte[0]);
        ProtocolDecoder decoder = new ProtocolDecoder();
        decoder.feed(bogus);
        assertThrows(ProtocolException.class, decoder::next);
    }

    @Test
    void enforcesMaxMessageLength() {
        ProtocolDecoder decoder = new ProtocolDecoder(8);
        decoder.feed(new byte[] {'D', 0, 0, 0, 20}); // claims length 20, over the limit
        assertThrows(ProtocolException.class, decoder::next);
    }

    private static BackendMessage decodeSingle(byte type, byte[] payload) {
        ProtocolDecoder decoder = new ProtocolDecoder();
        decoder.feed(FrameWriter.framed(type, payload));
        return decoder.next();
    }

    @Test
    void emptyBodiedMessagesDecodeWithNoPayload() {
        byte[] fixed = {
            MessageType.Backend.NO_DATA,
            MessageType.Backend.PARSE_COMPLETE,
            MessageType.Backend.BIND_COMPLETE,
            MessageType.Backend.CLOSE_COMPLETE,
            MessageType.Backend.COPY_DONE,
            MessageType.Backend.EMPTY_QUERY_RESPONSE,
            MessageType.Backend.PORTAL_SUSPENDED
        };
        for (byte type : fixed) {
            assertNotNull(decodeSingle(type, new byte[0]), "type 0x" + Integer.toHexString(type & 0xFF));
        }
    }

    @Test
    void emptyBodiedMessageWithTrailingBytesThrows() {
        // Any payload on a message the protocol defines as empty signals a desync.
        ProtocolException ex = assertThrows(
                ProtocolException.class, () -> decodeSingle(MessageType.Backend.BIND_COMPLETE, new byte[] {0x00}));
        assertTrue(ex.getMessage().contains("trailing"), ex.getMessage());
    }

    @Test
    void readyForQueryWithExactlyOneByteDecodes() {
        assertInstanceOf(ReadyForQuery.class, decodeSingle(MessageType.Backend.READY_FOR_QUERY, new byte[] {'I'}));
    }

    @Test
    void readyForQueryWithTrailingBytesThrows() {
        assertThrows(
                ProtocolException.class,
                () -> decodeSingle(MessageType.Backend.READY_FOR_QUERY, new byte[] {'I', 0x00}));
    }

    @Test
    void variableShapeMessageToleratesTrailingBytes() {
        // ParameterStatus is two C-strings; the strict policy does not apply, so extra
        // bytes after the second string are ignored (forward-compat leniency).
        byte[] body = concat(
                "application_name".getBytes(), new byte[] {0}, "psql".getBytes(), new byte[] {0}, new byte[] {0x7F, 0x7F
                });
        ParameterStatus status =
                assertInstanceOf(ParameterStatus.class, decodeSingle(MessageType.Backend.PARAMETER_STATUS, body));
        assertTrue(status.name().equals("application_name"), status.name());
    }
}
