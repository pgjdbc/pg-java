package com.jackdb.pgjava.protocol;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import com.jackdb.pgjava.protocol.framing.Frame;
import com.jackdb.pgjava.protocol.framing.FrameReader;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.BackendKeyData;
import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.BindComplete;
import com.jackdb.pgjava.protocol.message.CloseComplete;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.CopyBothResponse;
import com.jackdb.pgjava.protocol.message.CopyData;
import com.jackdb.pgjava.protocol.message.CopyDone;
import com.jackdb.pgjava.protocol.message.CopyInResponse;
import com.jackdb.pgjava.protocol.message.CopyOutResponse;
import com.jackdb.pgjava.protocol.message.DataRow;
import com.jackdb.pgjava.protocol.message.EmptyQueryResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.FunctionCallResponse;
import com.jackdb.pgjava.protocol.message.NegotiateProtocolVersion;
import com.jackdb.pgjava.protocol.message.NoData;
import com.jackdb.pgjava.protocol.message.NoticeResponse;
import com.jackdb.pgjava.protocol.message.NotificationResponse;
import com.jackdb.pgjava.protocol.message.ParameterDescription;
import com.jackdb.pgjava.protocol.message.ParameterStatus;
import com.jackdb.pgjava.protocol.message.ParseComplete;
import com.jackdb.pgjava.protocol.message.PortalSuspended;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import com.jackdb.pgjava.protocol.message.RowDescription;

/**
 * The sans-I/O backend decode facade: turns a byte stream into typed
 * {@link BackendMessage} values.
 *
 * <p>Bytes are appended with {@link #feed(byte[])} as a transport reads them, and
 * decoded messages are pulled with {@link #next()} (returning {@code null} until a
 * full message has arrived). Framing and the pre-read size limit are delegated to a
 * {@link FrameReader} (ADR-0008); {@link #decode(Frame)} dispatches a single framed
 * message by its type byte.
 *
 * <p>This decodes the typed backend message stream that follows a successful startup.
 * The single-byte responses to {@code SSLRequest}/{@code GSSENCRequest} are not framed
 * messages and are handled by the transport before this decoder engages.
 *
 * <p>Not thread-safe; one decoder per connection, single-threaded per use (ADR-0005).
 */
public final class ProtocolDecoder {

    private final FrameReader frameReader;

    public ProtocolDecoder() {
        this(FrameReader.UNLIMITED);
    }

    public ProtocolDecoder(long maxMessageLength) {
        this.frameReader = new FrameReader(maxMessageLength);
    }

    public void feed(byte[] data) {
        frameReader.feed(data);
    }

    public void feed(byte[] data, int offset, int length) {
        frameReader.feed(data, offset, length);
    }

    /** Decodes the next complete backend message, or {@code null} if more bytes are needed. */
    public BackendMessage next() {
        Frame frame = frameReader.nextTypedFrame();
        return frame == null ? null : decode(frame);
    }

    /** Dispatches a single framed backend message to its decoder by type byte. */
    public static BackendMessage decode(Frame frame) {
        PgReadBuffer payload = frame.payloadReader();
        return switch (frame.type()) {
            case MessageType.Backend.AUTHENTICATION -> AuthenticationRequest.decode(payload);
            case MessageType.Backend.ERROR_RESPONSE -> ErrorResponse.decode(payload);
            case MessageType.Backend.NOTICE_RESPONSE -> NoticeResponse.decode(payload);
            case MessageType.Backend.PARAMETER_STATUS -> ParameterStatus.decode(payload);
            case MessageType.Backend.BACKEND_KEY_DATA -> BackendKeyData.decode(payload);
            case MessageType.Backend.READY_FOR_QUERY -> ReadyForQuery.decode(payload);
            case MessageType.Backend.ROW_DESCRIPTION -> RowDescription.decode(payload);
            case MessageType.Backend.NO_DATA -> NoData.decode();
            case MessageType.Backend.PARAMETER_DESCRIPTION -> ParameterDescription.decode(payload);
            case MessageType.Backend.DATA_ROW -> DataRow.decode(payload);
            case MessageType.Backend.COMMAND_COMPLETE -> CommandComplete.decode(payload);
            case MessageType.Backend.EMPTY_QUERY_RESPONSE -> EmptyQueryResponse.decode();
            case MessageType.Backend.PORTAL_SUSPENDED -> PortalSuspended.decode();
            case MessageType.Backend.PARSE_COMPLETE -> ParseComplete.decode();
            case MessageType.Backend.BIND_COMPLETE -> BindComplete.decode();
            case MessageType.Backend.CLOSE_COMPLETE -> CloseComplete.decode();
            case MessageType.Backend.NOTIFICATION_RESPONSE -> NotificationResponse.decode(payload);
            case MessageType.Backend.NEGOTIATE_PROTOCOL_VERSION -> NegotiateProtocolVersion.decode(payload);
            case MessageType.Backend.COPY_IN_RESPONSE -> CopyInResponse.decode(payload);
            case MessageType.Backend.COPY_OUT_RESPONSE -> CopyOutResponse.decode(payload);
            case MessageType.Backend.COPY_BOTH_RESPONSE -> CopyBothResponse.decode(payload);
            case MessageType.Backend.COPY_DATA -> CopyData.decode(payload);
            case MessageType.Backend.COPY_DONE -> CopyDone.decode();
            case MessageType.Backend.FUNCTION_CALL_RESPONSE -> FunctionCallResponse.decode(payload);
            default ->
                throw new ProtocolException(
                        "unknown backend message type: 0x" + Integer.toHexString(frame.type() & 0xFF));
        };
    }
}
