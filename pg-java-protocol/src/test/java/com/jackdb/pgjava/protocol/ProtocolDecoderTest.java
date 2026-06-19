package com.jackdb.pgjava.protocol;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.protocol.corpus.WireCorpus;
import com.jackdb.pgjava.protocol.framing.Frame;
import com.jackdb.pgjava.protocol.framing.FrameReader;
import com.jackdb.pgjava.protocol.framing.FrameWriter;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.BackendKeyData;
import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.ParameterStatus;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;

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
}
