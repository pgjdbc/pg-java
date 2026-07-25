package org.postgresql.client.protocol.message;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

class AuthenticationRequestTest {

    private static PgReadBuffer payload(int subtype, byte[] data) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(subtype);
        buf.writeBytes(data);
        return new PgReadBuffer(buf.toByteArray());
    }

    @Test
    void decodesOk() {
        AuthenticationRequest auth = AuthenticationRequest.decode(payload(0, new byte[0]));
        assertInstanceOf(AuthenticationRequest.Ok.class, auth);
        assertEquals(0, auth.subtype());
    }

    @Test
    void decodesCleartextPassword() {
        AuthenticationRequest auth = AuthenticationRequest.decode(payload(3, new byte[0]));
        assertInstanceOf(AuthenticationRequest.CleartextPassword.class, auth);
    }

    @Test
    void decodesMd5PasswordSalt() {
        byte[] salt = {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF};
        AuthenticationRequest auth = AuthenticationRequest.decode(payload(5, salt));
        AuthenticationRequest.Md5Password md5 = assertInstanceOf(AuthenticationRequest.Md5Password.class, auth);
        assertArrayEquals(salt, md5.salt());
    }

    @Test
    void md5WithShortSaltThrows() {
        assertThrows(ProtocolException.class, () -> AuthenticationRequest.decode(payload(5, new byte[] {1, 2})));
    }

    @Test
    void decodesSaslMechanismList() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(10);
        buf.writeCString("SCRAM-SHA-256");
        buf.writeCString("SCRAM-SHA-256-PLUS");
        buf.writeByte(0); // empty-string terminator
        AuthenticationRequest auth = AuthenticationRequest.decode(new PgReadBuffer(buf.toByteArray()));

        AuthenticationRequest.Sasl sasl = assertInstanceOf(AuthenticationRequest.Sasl.class, auth);
        assertEquals(List.of("SCRAM-SHA-256", "SCRAM-SHA-256-PLUS"), sasl.mechanisms());
    }

    @Test
    void saslWithoutTerminatorThrows() {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(10);
        buf.writeCString("SCRAM-SHA-256");
        // no terminating empty string
        assertThrows(ProtocolException.class, () -> AuthenticationRequest.decode(new PgReadBuffer(buf.toByteArray())));
    }

    @Test
    void decodesSaslContinueAndFinalData() {
        byte[] continueData = "r=abc123,s=salt,i=4096".getBytes();
        AuthenticationRequest.SaslContinue cont = assertInstanceOf(
                AuthenticationRequest.SaslContinue.class, AuthenticationRequest.decode(payload(11, continueData)));
        assertArrayEquals(continueData, cont.data());

        byte[] finalData = "v=serverSignature".getBytes();
        AuthenticationRequest.SaslFinal fin = assertInstanceOf(
                AuthenticationRequest.SaslFinal.class, AuthenticationRequest.decode(payload(12, finalData)));
        assertArrayEquals(finalData, fin.data());
    }

    @Test
    void decodesUnsupportedMechanismsForCleanErrorReporting() {
        assertInstanceOf(AuthenticationRequest.KerberosV5.class, AuthenticationRequest.decode(payload(2, new byte[0])));
        assertInstanceOf(AuthenticationRequest.Gss.class, AuthenticationRequest.decode(payload(7, new byte[0])));
        assertInstanceOf(AuthenticationRequest.Sspi.class, AuthenticationRequest.decode(payload(9, new byte[0])));

        byte[] gssData = {1, 2, 3};
        AuthenticationRequest.GssContinue gssContinue = assertInstanceOf(
                AuthenticationRequest.GssContinue.class, AuthenticationRequest.decode(payload(8, gssData)));
        assertArrayEquals(gssData, gssContinue.data());
    }

    @Test
    void unknownSubtypeIsPreserved() {
        AuthenticationRequest auth = AuthenticationRequest.decode(payload(99, new byte[0]));
        AuthenticationRequest.Unknown unknown = assertInstanceOf(AuthenticationRequest.Unknown.class, auth);
        assertEquals(99, unknown.subtype());
    }
}
