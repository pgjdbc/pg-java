package org.postgresql.client.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ProtocolConstantsTest {

    @Test
    void protocolVersionCodesMatchKnownValues() {
        assertEquals(196608, ProtocolConstants.PROTOCOL_3_0);
        assertEquals(196610, ProtocolConstants.PROTOCOL_3_2);
        assertEquals(ProtocolConstants.PROTOCOL_3_0, ProtocolConstants.protocolVersion(3, 0));
        assertEquals(ProtocolConstants.PROTOCOL_3_2, ProtocolConstants.protocolVersion(3, 2));
    }

    @Test
    void protocolVersionMajorMinorRoundTrips() {
        int code = ProtocolConstants.protocolVersion(3, 2);
        assertEquals(3, ProtocolConstants.protocolMajor(code));
        assertEquals(2, ProtocolConstants.protocolMinor(code));
    }

    @Test
    void requestCodesMatchKnownValues() {
        assertEquals(80877102, ProtocolConstants.CANCEL_REQUEST_CODE);
        assertEquals(80877103, ProtocolConstants.SSL_REQUEST_CODE);
        assertEquals(80877104, ProtocolConstants.GSSENC_REQUEST_CODE);
    }

    @Test
    void requestCodesUseTheReservedMajorNumber() {
        // The reserved "version" 1234 can never collide with a real protocol major.
        assertEquals(1234, ProtocolConstants.protocolMajor(ProtocolConstants.SSL_REQUEST_CODE));
    }

    @Test
    void formatCodes() {
        assertEquals(0, ProtocolConstants.FORMAT_TEXT);
        assertEquals(1, ProtocolConstants.FORMAT_BINARY);
    }

    @Test
    void transactionStatusBytes() {
        assertEquals((byte) 'I', ProtocolConstants.TX_STATUS_IDLE);
        assertEquals((byte) 'T', ProtocolConstants.TX_STATUS_IN_TRANSACTION);
        assertEquals((byte) 'E', ProtocolConstants.TX_STATUS_FAILED);
    }

    @Test
    void authenticationSubtypes() {
        assertEquals(0, ProtocolConstants.AUTH_OK);
        assertEquals(3, ProtocolConstants.AUTH_CLEARTEXT_PASSWORD);
        assertEquals(5, ProtocolConstants.AUTH_MD5_PASSWORD);
        assertEquals(10, ProtocolConstants.AUTH_SASL);
        assertEquals(11, ProtocolConstants.AUTH_SASL_CONTINUE);
        assertEquals(12, ProtocolConstants.AUTH_SASL_FINAL);
    }
}
