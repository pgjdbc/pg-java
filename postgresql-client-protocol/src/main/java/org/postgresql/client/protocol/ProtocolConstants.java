package org.postgresql.client.protocol;

/**
 * Numeric and byte constants of the PostgreSQL frontend/backend protocol that are
 * not message type bytes (those live in {@link MessageType}) or type OIDs (those
 * live in {@link Oids}).
 *
 * <p>Protocol version codes and the special startup-style request codes share the
 * same 32-bit "version" field of a length-prefixed startup packet; the request
 * codes use a reserved major number (1234) that can never be a real version.
 */
public final class ProtocolConstants {

    private ProtocolConstants() {}

    // -- Protocol versions: int32 encoded as (major << 16) | minor. --

    /** Protocol 3.0 (196608); the default for maximum compatibility (ADR-0004). */
    public static final int PROTOCOL_3_0 = 196608;

    /** Protocol 3.2 (196610); PG18+, opt-in via protocolVersion=latest/3.2 (ADR-0004). */
    public static final int PROTOCOL_3_2 = 196610;

    /** Encodes a protocol version code from its major and minor parts. */
    public static int protocolVersion(int major, int minor) {
        return (major << 16) | (minor & 0xFFFF);
    }

    /** Extracts the major part of a protocol version code. */
    public static int protocolMajor(int versionCode) {
        return versionCode >>> 16;
    }

    /** Extracts the minor part of a protocol version code. */
    public static int protocolMinor(int versionCode) {
        return versionCode & 0xFFFF;
    }

    // -- Special request codes (sent in place of a protocol version). --

    /** CancelRequest code ({@code 80877102 = (1234 << 16) | 5678}). */
    public static final int CANCEL_REQUEST_CODE = (1234 << 16) | 5678;

    /** SSLRequest code ({@code 80877103 = (1234 << 16) | 5679}). */
    public static final int SSL_REQUEST_CODE = (1234 << 16) | 5679;

    /** GSSENCRequest code ({@code 80877104 = (1234 << 16) | 5680}). */
    public static final int GSSENC_REQUEST_CODE = (1234 << 16) | 5680;

    // -- Field/parameter format codes (int16 on the wire). --

    public static final int FORMAT_TEXT = 0;
    public static final int FORMAT_BINARY = 1;

    // -- Transaction status indicators carried by ReadyForQuery. --

    /** Idle: not in a transaction block. */
    public static final byte TX_STATUS_IDLE = 'I';

    /** In a transaction block. */
    public static final byte TX_STATUS_IN_TRANSACTION = 'T';

    /** In a failed transaction block (queries rejected until rollback). */
    public static final byte TX_STATUS_FAILED = 'E';

    // -- Authentication request subtypes (the int32 that follows 'R'). --

    public static final int AUTH_OK = 0;
    public static final int AUTH_KERBEROS_V5 = 2;
    public static final int AUTH_CLEARTEXT_PASSWORD = 3;
    public static final int AUTH_MD5_PASSWORD = 5;
    public static final int AUTH_GSS = 7;
    public static final int AUTH_GSS_CONTINUE = 8;
    public static final int AUTH_SSPI = 9;
    public static final int AUTH_SASL = 10;
    public static final int AUTH_SASL_CONTINUE = 11;
    public static final int AUTH_SASL_FINAL = 12;
}
