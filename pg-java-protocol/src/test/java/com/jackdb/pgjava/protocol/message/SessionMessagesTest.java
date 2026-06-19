package com.jackdb.pgjava.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.protocol.ProtocolException;
import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import org.junit.jupiter.api.Test;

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
    void transactionStatusRoundTripsCodes() {
        for (TransactionStatus s : TransactionStatus.values()) {
            assertEquals(s, TransactionStatus.fromCode(s.code()));
        }
    }
}
