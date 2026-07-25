package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class SessionMessagesTest {

    @Test
    void parameterStatusDecodesNameAndValue() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeCString("server_version");
        buf.writeCString("18.0");
        ParameterStatus status = ParameterStatus.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals("server_version", status.name());
        assertEquals("18.0", status.value());
    }

    @Test
    void backendKeyDataDecodesFixedFourByteSecret() {
        // Protocol 3.0 shape: pid + exactly 4 secret bytes.
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(12345);
        buf.writeBytes(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});
        BackendKeyData key = BackendKeyData.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(12345, key.processId());
        assertEquals(4, key.secretKeyLength());
        assertArrayEquals(new byte[] {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE}, key.secretKey());
    }

    @Test
    void backendKeyDataDecodesVariableLengthSecret() {
        // Protocol 3.2 shape: pid + a longer secret (here 32 bytes).
        byte[] secret = new byte[32];
        for (int i = 0; i < secret.length; i++) {
            secret[i] = (byte) (i + 1);
        }
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(777);
        buf.writeBytes(secret);
        BackendKeyData key = BackendKeyData.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(777, key.processId());
        assertEquals(32, key.secretKeyLength());
        assertArrayEquals(secret, key.secretKey());
    }

    @Test
    void backendKeyDataRejectsSecretShorterThanFourBytes() {
        // pid + a 2-byte secret: too short to form a valid CancelRequest, so decode must reject it.
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(42);
        buf.writeBytes(new byte[] {0x01, 0x02});
        byte[] payload = buf.toByteArray();
        assertThrows(ProtocolException.class, () -> BackendKeyData.decode(new PgReadBuffer(payload)));

        // The degenerate case of no secret at all is likewise rejected.
        PgWriteBuffer empty = new PgWriteBuffer();
        empty.writeInt(42);
        byte[] noSecret = empty.toByteArray();
        assertThrows(ProtocolException.class, () -> BackendKeyData.decode(new PgReadBuffer(noSecret)));
    }

    @Test
    void backendKeyDataAcceptsOversizedOpaqueSecret() {
        // An opaque middleware key beyond the spec's 256-byte ceiling must round-trip unchanged.
        byte[] secret = new byte[300];
        for (int i = 0; i < secret.length; i++) {
            secret[i] = (byte) i;
        }
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(99);
        buf.writeBytes(secret);
        BackendKeyData key = BackendKeyData.decode(new PgReadBuffer(buf.toByteArray()));
        assertEquals(99, key.processId());
        assertEquals(300, key.secretKeyLength());
        assertArrayEquals(secret, key.secretKey());
    }

    @Test
    void readyForQueryDecodesEachStatus() {
        assertEquals(
                TransactionStatus.IDLE,
                ReadyForQuery.decode(new PgReadBuffer(new byte[] {'I'})).status());
        assertEquals(
                TransactionStatus.IN_TRANSACTION,
                ReadyForQuery.decode(new PgReadBuffer(new byte[] {'T'})).status());
        assertEquals(
                TransactionStatus.FAILED,
                ReadyForQuery.decode(new PgReadBuffer(new byte[] {'E'})).status());
    }

    @Test
    void readyForQueryPreservesRawByteAndRejectsUnknownStatus() {
        ReadyForQuery rfq = ReadyForQuery.decode(new PgReadBuffer(new byte[] {'X'}));
        assertEquals((byte) 'X', rfq.transactionStatusCode());
        // Decoding succeeds; only interpreting an unknown status fails.
        assertThrows(ProtocolException.class, rfq::status);
    }

    @Test
    void readyForQueryInternsKnownStatusesButNotUnknown() {
        // Task 9: every query ends with a ReadyForQuery, so decode returns one interned instance per
        // valid status byte rather than allocating a record each time. An unknown byte still allocates.
        for (byte code : new byte[] {'I', 'T', 'E'}) {
            assertSame(
                    ReadyForQuery.decode(new PgReadBuffer(new byte[] {code})),
                    ReadyForQuery.decode(new PgReadBuffer(new byte[] {code})));
        }
        assertNotSame(
                ReadyForQuery.decode(new PgReadBuffer(new byte[] {'X'})),
                ReadyForQuery.decode(new PgReadBuffer(new byte[] {'X'})));
    }

    @Test
    void transactionStatusRoundTripsCodes() {
        for (TransactionStatus s : TransactionStatus.values()) {
            assertEquals(s, TransactionStatus.fromCode(s.code()));
        }
    }
}
