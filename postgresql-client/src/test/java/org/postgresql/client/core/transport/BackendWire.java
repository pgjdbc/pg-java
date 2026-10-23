package org.postgresql.client.core.transport;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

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

    /** A NotificationResponse ('A'): notifying backend pid, channel, payload. */
    public static byte[] notificationResponse(int processId, String channel, String payload) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(processId);
        buf.writeCString(channel);
        buf.writeCString(payload);
        return framed(MessageType.Backend.NOTIFICATION_RESPONSE, buf.toByteArray());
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

    /** A CopyInResponse ('G') in text format with {@code columnCount} text columns. */
    public static byte[] copyInResponse(int columnCount) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte(0); // overall format: text
        buf.writeShort(columnCount);
        for (int i = 0; i < columnCount; i++) {
            buf.writeShort(0); // per-column format: text
        }
        return framed(MessageType.Backend.COPY_IN_RESPONSE, buf.toByteArray());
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

    /** A NoticeResponse: the same field encoding as an ErrorResponse, under the 'N' type byte. */
    public static byte[] noticeResponse(String message) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeByte('S');
        buf.writeCString("NOTICE");
        buf.writeByte('C');
        buf.writeCString("00000");
        buf.writeByte('M');
        buf.writeCString(message);
        buf.writeByte(0);
        return framed(MessageType.Backend.NOTICE_RESPONSE, buf.toByteArray());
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

    /** As a server sends it: the version field carries the whole code, 3 in the major half. */
    public static byte[] negotiateProtocolVersion(int newestMinorVersion, String... unsupportedOptions) {
        return negotiateProtocolVersionCode(
                ProtocolConstants.protocolVersion(3, newestMinorVersion), unsupportedOptions);
    }

    /** A NegotiateProtocolVersion carrying {@code versionCode} as is. */
    public static byte[] negotiateProtocolVersionCode(int versionCode, String... unsupportedOptions) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeInt(versionCode);
        buf.writeInt(unsupportedOptions.length);
        for (String option : unsupportedOptions) {
            buf.writeCString(option);
        }
        return framed(MessageType.Backend.NEGOTIATE_PROTOCOL_VERSION, buf.toByteArray());
    }

    public static byte[] parseComplete() {
        return framed(MessageType.Backend.PARSE_COMPLETE, new byte[0]);
    }

    public static byte[] bindComplete() {
        return framed(MessageType.Backend.BIND_COMPLETE, new byte[0]);
    }

    public static byte[] closeComplete() {
        return framed(MessageType.Backend.CLOSE_COMPLETE, new byte[0]);
    }

    public static byte[] noData() {
        return framed(MessageType.Backend.NO_DATA, new byte[0]);
    }

    /** A PortalSuspended, sent when a bounded Execute stops at its row limit. */
    public static byte[] portalSuspended() {
        return framed(MessageType.Backend.PORTAL_SUSPENDED, new byte[0]);
    }

    /** A ParameterDescription with the given parameter type OIDs (empty for none). */
    public static byte[] parameterDescription(int... typeOids) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(typeOids.length);
        for (int oid : typeOids) {
            buf.writeInt(oid);
        }
        return framed(MessageType.Backend.PARAMETER_DESCRIPTION, buf.toByteArray());
    }

    /** A single-column RowDescription with the given type OID and wire format code (text or binary). */
    public static byte[] rowDescription1(String name, int typeOid, int formatCode) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(1);
        buf.writeCString(name);
        buf.writeInt(0); // table OID
        buf.writeShort(0); // attribute number
        buf.writeInt(typeOid);
        buf.writeShort(-1); // typlen
        buf.writeInt(-1); // atttypmod
        buf.writeShort(formatCode);
        return framed(MessageType.Backend.ROW_DESCRIPTION, buf.toByteArray());
    }

    /** A DataRow with raw binary column values; a {@code null} element is SQL NULL. */
    public static byte[] dataRowBinary(byte[]... columns) {
        PgWriteBuffer buf = new PgWriteBuffer();
        buf.writeShort(columns.length);
        for (byte[] value : columns) {
            if (value == null) {
                buf.writeInt(-1);
            } else {
                buf.writeInt(value.length);
                buf.writeBytes(value);
            }
        }
        return framed(MessageType.Backend.DATA_ROW, buf.toByteArray());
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
