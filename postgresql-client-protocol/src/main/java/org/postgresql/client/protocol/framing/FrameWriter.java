package org.postgresql.client.protocol.framing;

import java.util.function.Consumer;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;

/**
 * Assembles outbound protocol frames into a {@link PgWriteBuffer}.
 *
 * <p>A frame is opened with {@link #beginMessage(byte)} (a typed message: type byte
 * followed by a reserved length prefix) or {@link #beginTypelessMessage()} (a
 * startup-phase message: length prefix only). Body fields are then written through
 * {@link #buffer()}, and {@link #endMessage()} back-fills the length prefix with the
 * now-known value (which counts the prefix itself plus the body, but not the type
 * byte, matching {@link FrameReader}). {@link #message(byte, Consumer)} wraps the
 * begin/write/end sequence so the length is never left unfinalized.
 *
 * <p>Not thread-safe; single-threaded per use (ADR-0005).
 */
public final class FrameWriter {

    private final PgWriteBuffer buf;
    private int openLengthPosition = -1;

    public FrameWriter() {
        this(new PgWriteBuffer());
    }

    public FrameWriter(PgWriteBuffer buffer) {
        if (buffer == null) {
            throw new NullPointerException("buffer");
        }
        this.buf = buffer;
    }

    /** The underlying buffer; write body fields here between begin and end. */
    public PgWriteBuffer buffer() {
        return buf;
    }

    /** Opens a typed message: writes the type byte and reserves the length prefix. */
    public FrameWriter beginMessage(byte type) {
        requireNoOpenMessage();
        buf.writeByte(type);
        openLengthPosition = buf.reserveInt();
        return this;
    }

    /** Opens a typeless startup-phase message: reserves the length prefix only. */
    public FrameWriter beginTypelessMessage() {
        requireNoOpenMessage();
        openLengthPosition = buf.reserveInt();
        return this;
    }

    /** Closes the open message, back-filling its length prefix. */
    public FrameWriter endMessage() {
        if (openLengthPosition < 0) {
            throw new IllegalStateException("no message is open");
        }
        int length = buf.length() - openLengthPosition;
        buf.setInt(openLengthPosition, length);
        openLengthPosition = -1;
        return this;
    }

    /** Writes a complete typed message, invoking {@code body} to fill the payload. */
    public FrameWriter message(byte type, Consumer<PgWriteBuffer> body) {
        beginMessage(type);
        body.accept(buf);
        return endMessage();
    }

    /** Writes a complete typeless message, invoking {@code body} to fill the payload. */
    public FrameWriter typelessMessage(Consumer<PgWriteBuffer> body) {
        beginTypelessMessage();
        body.accept(buf);
        return endMessage();
    }

    /** Returns a copy of the bytes written so far. */
    public byte[] toByteArray() {
        return buf.toByteArray();
    }

    /** Discards all written bytes for reuse; any open message is abandoned. */
    public void reset() {
        buf.reset();
        openLengthPosition = -1;
    }

    /**
     * Rolls the buffer back to {@code mark} (a {@link PgWriteBuffer#length()} observed at a message
     * boundary), abandoning any message left open by an encode that threw midway. The mark must sit
     * between messages -- never inside one written before it -- so clearing the open-message state
     * cannot orphan a frame the caller still means to finish (ADR-0019 queue-time atomicity).
     */
    public void truncateTo(int mark) {
        buf.truncate(mark);
        openLengthPosition = -1;
    }

    private void requireNoOpenMessage() {
        if (openLengthPosition >= 0) {
            throw new IllegalStateException("a message is already open; call endMessage() first");
        }
    }

    /** Frames an already-encoded payload as a typed message. */
    public static byte[] framed(byte type, byte[] payload) {
        PgWriteBuffer buf = new PgWriteBuffer(1 + 4 + payload.length);
        buf.writeByte(type);
        buf.writeInt(4 + payload.length);
        buf.writeBytes(payload);
        return buf.toByteArray();
    }

    /** Frames an already-encoded payload as a typeless startup-phase message. */
    public static byte[] framedTypeless(byte[] payload) {
        PgWriteBuffer buf = new PgWriteBuffer(4 + payload.length);
        buf.writeInt(4 + payload.length);
        buf.writeBytes(payload);
        return buf.toByteArray();
    }
}
