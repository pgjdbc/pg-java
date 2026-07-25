package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

/**
 * Golden round-trip tests against byte vectors hand-derived from the PostgreSQL
 * protocol message-format specification (not produced by this module's own encoder),
 * so an encoder/decoder bug cannot silently agree with itself (ADR-0003). These
 * vectors are promoted into the structured wire-compatibility corpus in C2.14 and can
 * be augmented there with captured libpq/Wireshark traffic.
 */
class GoldenRoundTripTest {

    private static byte[] hex(String spacedHex) {
        String compact = spacedHex.replace(" ", "");
        byte[] out = new byte[compact.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(compact.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static Frame frameOf(byte[] bytes, boolean typed) {
        FrameReader reader = new FrameReader();
        reader.feed(bytes);
        return typed ? reader.nextTypedFrame() : reader.nextTypelessFrame();
    }

    // -- Frontend: message.encode() must reproduce the golden bytes exactly. --

    @Test
    void sslRequestGolden() {
        assertArrayEquals(hex("00 00 00 08 04 d2 16 2f"), SSLRequest.instance().toByteArray());
    }

    @Test
    void queryGolden() {
        // 'Q', length 13, "SELECT 1\0"
        byte[] golden = hex("51 00 00 00 0d 53 45 4c 45 43 54 20 31 00");
        assertArrayEquals(golden, new Query("SELECT 1").toByteArray());
    }

    @Test
    void startupMessageGolden() {
        // length 23, version 3.0 (00 03 00 00), "user\0postgres\0", terminator
        byte[] golden = hex("00 00 00 17 00 03 00 00 75 73 65 72 00 70 6f 73 74 67 72 65 73 00 00");
        StartupMessage startup = new StartupMessage(
                ProtocolConstants.PROTOCOL_3_0, List.of(new StartupMessage.Parameter("user", "postgres")));
        assertArrayEquals(golden, startup.toByteArray());
    }

    @Test
    void terminateSyncFlushGolden() {
        assertArrayEquals(hex("58 00 00 00 04"), Terminate.instance().toByteArray());
        assertArrayEquals(hex("53 00 00 00 04"), Sync.instance().toByteArray());
        assertArrayEquals(hex("48 00 00 00 04"), Flush.instance().toByteArray());
    }

    // -- Backend: decoding the golden bytes must yield the expected message. --

    @Test
    void authenticationOkGolden() {
        Frame frame = frameOf(hex("52 00 00 00 08 00 00 00 00"), true);
        assertInstanceOf(AuthenticationRequest.Ok.class, AuthenticationRequest.decode(frame.payloadReader()));
    }

    @Test
    void authenticationMd5Golden() {
        Frame frame = frameOf(hex("52 00 00 00 0c 00 00 00 05 01 02 03 04"), true);
        AuthenticationRequest auth = AuthenticationRequest.decode(frame.payloadReader());
        AuthenticationRequest.Md5Password md5 = assertInstanceOf(AuthenticationRequest.Md5Password.class, auth);
        assertArrayEquals(hex("01 02 03 04"), md5.salt());
    }

    @Test
    void readyForQueryGolden() {
        Frame frame = frameOf(hex("5a 00 00 00 05 49"), true);
        assertEquals(
                TransactionStatus.IDLE,
                ReadyForQuery.decode(frame.payloadReader()).status());
    }

    @Test
    void backendKeyDataGolden() {
        Frame frame = frameOf(hex("4b 00 00 00 0c 00 00 00 01 00 00 00 02"), true);
        BackendKeyData key = BackendKeyData.decode(frame.payloadReader());
        assertEquals(1, key.processId());
        assertEquals(4, key.secretKeyLength());
    }

    @Test
    void parameterStatusGolden() {
        // 'S', "client_encoding\0UTF8\0"
        byte[] bytes = hex("53 00 00 00 19 63 6c 69 65 6e 74 5f 65 6e 63 6f 64 69 6e 67 00 55 54 46 38 00");
        ParameterStatus status = ParameterStatus.decode(frameOf(bytes, true).payloadReader());
        assertEquals("client_encoding", status.name());
        assertEquals("UTF8", status.value());
    }

    @Test
    void commandCompleteGolden() {
        // 'C', "INSERT 0 1\0"
        byte[] bytes = hex("43 00 00 00 0f 49 4e 53 45 52 54 20 30 20 31 00");
        CommandComplete cc = CommandComplete.decode(frameOf(bytes, true).payloadReader());
        assertEquals("INSERT", cc.command());
        assertEquals(1, cc.affectedRows());
        assertEquals(0, cc.insertOid());
    }
}
