package org.postgresql.client.protocol.message;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * The backend {@code Authentication} message family ('R'): an int32 subtype followed
 * by subtype-specific data.
 *
 * <p>Every subtype is decoded, including the mechanisms this driver does not perform
 * (Kerberos V5, GSS, SSPI), so the core layer can report a clear "unsupported
 * authentication mechanism" error rather than treating it as a protocol violation
 * (ADR-0004). An unrecognized subtype decodes to {@link Unknown} for the same reason.
 */
public sealed interface AuthenticationRequest extends BackendMessage
        permits AuthenticationRequest.Ok,
                AuthenticationRequest.KerberosV5,
                AuthenticationRequest.CleartextPassword,
                AuthenticationRequest.Md5Password,
                AuthenticationRequest.Gss,
                AuthenticationRequest.GssContinue,
                AuthenticationRequest.Sspi,
                AuthenticationRequest.Sasl,
                AuthenticationRequest.SaslContinue,
                AuthenticationRequest.SaslFinal,
                AuthenticationRequest.Unknown {

    /** The int32 subtype code that followed the 'R' message tag. */
    int subtype();

    /** Decodes the subtype and its data from the payload. */
    static AuthenticationRequest decode(PgReadBuffer payload) {
        int subtype = payload.readInt();
        return switch (subtype) {
            case ProtocolConstants.AUTH_OK -> new Ok();
            case ProtocolConstants.AUTH_KERBEROS_V5 -> new KerberosV5();
            case ProtocolConstants.AUTH_CLEARTEXT_PASSWORD -> new CleartextPassword();
            case ProtocolConstants.AUTH_MD5_PASSWORD -> new Md5Password(payload.readBytes(4));
            case ProtocolConstants.AUTH_GSS -> new Gss();
            case ProtocolConstants.AUTH_GSS_CONTINUE -> new GssContinue(remaining(payload));
            case ProtocolConstants.AUTH_SSPI -> new Sspi();
            case ProtocolConstants.AUTH_SASL -> new Sasl(readMechanisms(payload));
            case ProtocolConstants.AUTH_SASL_CONTINUE -> new SaslContinue(remaining(payload));
            case ProtocolConstants.AUTH_SASL_FINAL -> new SaslFinal(remaining(payload));
            default -> new Unknown(subtype);
        };
    }

    private static byte[] remaining(PgReadBuffer payload) {
        return payload.readBytes(payload.remaining());
    }

    /** Reads the NUL-terminated SASL mechanism names, ending at the empty-string terminator. */
    private static List<String> readMechanisms(PgReadBuffer payload) {
        List<String> mechanisms = new ArrayList<>();
        for (String name = payload.readCString(); !name.isEmpty(); name = payload.readCString()) {
            mechanisms.add(name);
        }
        return Collections.unmodifiableList(mechanisms);
    }

    /** AuthenticationOk: authentication succeeded. */
    record Ok() implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_OK;
        }
    }

    /** AuthenticationKerberosV5 (decoded only; not performed). */
    record KerberosV5() implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_KERBEROS_V5;
        }
    }

    /** AuthenticationCleartextPassword: send the password in clear (over TLS). */
    record CleartextPassword() implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_CLEARTEXT_PASSWORD;
        }
    }

    /** AuthenticationMD5Password: hash the password with the given 4-byte salt. */
    record Md5Password(byte[] salt) implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_MD5_PASSWORD;
        }
    }

    /** AuthenticationGSS (decoded only; not performed). */
    record Gss() implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_GSS;
        }
    }

    /** AuthenticationGSSContinue (decoded only; not performed). */
    record GssContinue(byte[] data) implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_GSS_CONTINUE;
        }
    }

    /** AuthenticationSSPI (decoded only; not performed). */
    record Sspi() implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_SSPI;
        }
    }

    /** AuthenticationSASL: the server-offered SASL mechanism names, in order. */
    record Sasl(List<String> mechanisms) implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_SASL;
        }
    }

    /** AuthenticationSASLContinue: opaque SASL challenge bytes (server-first-message). */
    record SaslContinue(byte[] data) implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_SASL_CONTINUE;
        }
    }

    /** AuthenticationSASLFinal: opaque SASL completion bytes (server-final-message). */
    record SaslFinal(byte[] data) implements AuthenticationRequest {
        @Override
        public int subtype() {
            return ProtocolConstants.AUTH_SASL_FINAL;
        }
    }

    /** An unrecognized authentication subtype, preserved so the core can error clearly. */
    record Unknown(int subtype) implements AuthenticationRequest {}
}
