package org.postgresql.client.protocol;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.BindComplete;
import org.postgresql.client.protocol.message.CloseComplete;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.CopyBothResponse;
import org.postgresql.client.protocol.message.CopyData;
import org.postgresql.client.protocol.message.CopyDone;
import org.postgresql.client.protocol.message.CopyInResponse;
import org.postgresql.client.protocol.message.CopyOutResponse;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.EmptyQueryResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.FunctionCallResponse;
import org.postgresql.client.protocol.message.NegotiateProtocolVersion;
import org.postgresql.client.protocol.message.NoData;
import org.postgresql.client.protocol.message.NoticeResponse;
import org.postgresql.client.protocol.message.NotificationResponse;
import org.postgresql.client.protocol.message.ParameterDescription;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.postgresql.client.protocol.message.ParseComplete;
import org.postgresql.client.protocol.message.PortalSuspended;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.RowDescription;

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
    // One reused DataRow re-filled per row on the decode hot path (task 3): a steady-state result
    // stream allocates no DataRow (nor its index array) per row. Per-decoder (per-connection) state,
    // so it is not shared across connections; the static decode() path still returns a fresh row.
    private final DataRow reusableDataRow = new DataRow();

    public ProtocolDecoder() {
        this(FrameReader.DEFAULT_MAX_MESSAGE_LENGTH);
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

    /**
     * Reads bytes directly from {@code filler} into the framing buffer, avoiding the staging copy a
     * {@link #feed} caller incurs. See {@link FrameReader#fillFrom(FrameReader.Filler)}.
     */
    public int fillFrom(FrameReader.Filler filler) {
        return frameReader.fillFrom(filler);
    }

    /** Decodes the next complete backend message, or {@code null} if more bytes are needed. */
    public @Nullable BackendMessage next() {
        // Reused frame + cursor: the decoder consumes each frame synchronously and every decoder copies
        // out what it retains (DataRow follows the transient-row contract), so nothing outlives this call
        // and a steady-state connection allocates no Frame/PgReadBuffer per message (task 2).
        Frame frame = frameReader.nextTypedFrameReused();
        if (frame == null) {
            return null;
        }
        // DataRow is the per-row hot path: re-fill one reused row rather than allocating per row (task 3).
        // It carries no fixed-shape trailing-byte check (it is variable-length), so decode it directly.
        if (frame.type() == MessageType.Backend.DATA_ROW) {
            reusableDataRow.readFrom(frame.payloadReader());
            return reusableDataRow;
        }
        return decode(frame);
    }

    /** See {@link FrameReader#limitMessageLength(long)}. */
    public void limitMessageLength(long limit) {
        frameReader.limitMessageLength(limit);
    }

    /** See {@link FrameReader#clearMessageLengthLimit()}. */
    public void clearMessageLengthLimit() {
        frameReader.clearMessageLengthLimit();
    }

    /** Releases an oversized framing buffer once idle; see {@link FrameReader#shrinkIfIdle()}. */
    public void shrinkIfIdle() {
        frameReader.shrinkIfIdle();
    }

    /** Dispatches a single framed backend message to its decoder by type byte. */
    public static BackendMessage decode(Frame frame) {
        PgReadBuffer payload = frame.payloadReader();
        BackendMessage message = decodeBody(frame, payload);
        // Strict trailing-byte policy for fixed-shape messages (ADR-0004, principle
        // #7): the empty-bodied messages and ReadyForQuery have a length the protocol
        // fixes exactly, with no room for a variable tail. Bytes left over after they
        // decode mean a corrupt/hostile server or a frame desync, so fail fast rather
        // than silently discard them. Variable-shape messages stay lenient so a future
        // protocol minor version may append fields without breaking this decoder.
        if (isFixedShape(frame.type()) && payload.hasRemaining()) {
            throw new ProtocolException("unexpected " + payload.remaining()
                    + " trailing byte(s) after fixed-shape backend message 0x"
                    + Integer.toHexString(frame.type() & 0xFF));
        }
        return message;
    }

    /**
     * Whether the given backend message type has a protocol-fixed length with no
     * variable tail (the empty-bodied control messages and the single-byte
     * {@code ReadyForQuery}), for which trailing payload bytes are rejected.
     */
    private static boolean isFixedShape(byte type) {
        return switch (type) {
            case MessageType.Backend.NO_DATA,
                    MessageType.Backend.PARSE_COMPLETE,
                    MessageType.Backend.BIND_COMPLETE,
                    MessageType.Backend.CLOSE_COMPLETE,
                    MessageType.Backend.COPY_DONE,
                    MessageType.Backend.EMPTY_QUERY_RESPONSE,
                    MessageType.Backend.PORTAL_SUSPENDED,
                    MessageType.Backend.READY_FOR_QUERY -> true;
            default -> false;
        };
    }

    private static BackendMessage decodeBody(Frame frame, PgReadBuffer payload) {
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
