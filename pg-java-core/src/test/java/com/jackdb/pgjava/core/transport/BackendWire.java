package com.jackdb.pgjava.core.transport;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import com.jackdb.pgjava.protocol.framing.FrameWriter;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Builds backend (server-to-client) message bytes for the mock server and orchestration
 * tests. The protocol module encodes frontend messages and decodes backend messages; this
 * provides the inverse (test-only) for backend messages.
 */
public final class BackendWire {

    private BackendWire() {}

    private static byte[] framed(byte type, byte[] payload) {
        return FrameWriter.framed(type, payload);
    }

    private static byte[] auth(int subtype, byte[] extra) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(subtype);
        if (extra != null) {
            buf.writeBytes(extra);
        }
        return framed(MessageType.Backend.AUTHENTICATION, buf.toByteArray());
    }

    public static byte[] authenticationOk() {
        return auth(ProtocolConstants.AUTH_OK, null);
    }

    public static byte[] authenticationCleartextPassword() {
        return auth(ProtocolConstants.AUTH_CLEARTEXT_PASSWORD, null);
    }

    public static byte[] authenticationMd5Password(byte[] salt) {
        return auth(ProtocolConstants.AUTH_MD5_PASSWORD, salt);
    }

    public static byte[] authenticationSasl(String... mechanisms) {
        PgWriteBuffer buf = new PgWriteBuffer();
        for (String mechanism : mechanisms) {
            buf.writeCString(mechanism);
        }
        buf.writeByte(0);
        return auth(ProtocolConstants.AUTH_SASL, buf.toByteArray());
    }

    public static byte[] authenticationSaslContinue(byte[] data) {
        return auth(ProtocolConstants.AUTH_SASL_CONTINUE, data);
    }

    public static byte[] authenticationSaslFinal(byte[] data) {
        return auth(ProtocolConstants.AUTH_SASL_FINAL, data);
    }

    public static byte[] parameterStatus(String name, String value) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeCString(name);
        buf.writeCString(value);
        return framed(MessageType.Backend.PARAMETER_STATUS, buf.toByteArray());
    }

    public static byte[] backendKeyData(int processId, int secret) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(processId);
        buf.writeInt(secret);
        return framed(MessageType.Backend.BACKEND_KEY_DATA, buf.toByteArray());
    }

    public static byte[] readyForQuery(char transactionStatus) {
        return framed(MessageType.Backend.READY_FOR_QUERY, new byte[] {(byte) transactionStatus});
    }

    public static byte[] commandComplete(String tag) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeCString(tag);
        return framed(MessageType.Backend.COMMAND_COMPLETE, buf.toByteArray());
    }

    public static byte[] errorResponse(String severity, String sqlState, String message) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte('S');
        buf.writeCString(severity);
        buf.writeByte('C');
        buf.writeCString(sqlState);
        buf.writeByte('M');
        buf.writeCString(message);
        buf.writeByte(0);
        return framed(MessageType.Backend.ERROR_RESPONSE, buf.toByteArray());
    }

    /** A RowDescription with text columns (typeOid text, format text). */
    public static byte[] rowDescription(String... columnNames) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(columnNames.length);
        for (String name : columnNames) {
            buf.writeCString(name);
            buf.writeInt(0); // table OID
            buf.writeShort(0); // attribute number
            buf.writeInt(Oids.TEXT);
            buf.writeShort(-1); // typlen
            buf.writeInt(-1); // atttypmod
            buf.writeShort(ProtocolConstants.FORMAT_TEXT);
        }
        return framed(MessageType.Backend.ROW_DESCRIPTION, buf.toByteArray());
    }

    /** A DataRow with text column values; a {@code null} element is SQL NULL. */
    public static byte[] dataRow(String... textColumns) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(textColumns.length);
        for (String value : textColumns) {
            if (value == null) {
                buf.writeInt(-1);
            } else {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                buf.writeInt(bytes.length);
                buf.writeBytes(bytes);
            }
        }
        return framed(MessageType.Backend.DATA_ROW, buf.toByteArray());
    }

    public static byte[] negotiateProtocolVersion(int newestMinorVersion, String... unsupportedOptions) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(newestMinorVersion);
        buf.writeInt(unsupportedOptions.length);
        for (String option : unsupportedOptions) {
            buf.writeCString(option);
        }
        return framed(MessageType.Backend.NEGOTIATE_PROTOCOL_VERSION, buf.toByteArray());
    }

    /** Concatenates several message byte arrays into one buffer. */
    public static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
