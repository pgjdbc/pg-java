package org.postgresql.client.protocol.framing;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * One framed protocol message: an optional type byte plus its payload (the bytes
 * after the 4-byte length prefix), held as a {@code (buffer, offset, length)} view.
 *
 * <p>Typed frames carry a message type tag (regular protocol messages, where
 * {@link #typed()} is true). Typeless frames are the startup-phase messages
 * (StartupMessage, SSLRequest, CancelRequest, GSSENCRequest) that have no type
 * byte, where {@link #typed()} is false and {@link #type()} is 0.
 *
 * <p>The payload excludes both the type byte and the length prefix. The {@code buffer}
 * is the reader's shared accumulation buffer, not a private copy: the view is valid
 * only until the reader is next fed more bytes (which may compact or grow the buffer).
 * A decoder therefore must copy out any bytes it retains beyond its own synchronous
 * decode call. Every backend decoder already does (C-strings and {@code readBytes}
 * copy); the sole exception is {@code DataRow}, whose per-row byte views are governed
 * by the transient-row contract (ADR-0005: a row is valid only until the next
 * {@code next()}). {@link #payloadReader()} reads directly from the shared buffer;
 * {@link #payload()} returns a defensive copy for callers that need to retain bytes.
 *
 * <p>A frame is a mutable flyweight: {@link FrameReader} may hand back the same instance
 * re-pointed per message (its reused-frame path, task 2). A caller must therefore finish
 * with a frame -- and the {@link #payloadReader()} it exposes -- before pulling the next
 * one; this is the same transient-lifetime rule the shared buffer already imposes. The
 * per-frame allocating {@code FrameReader} methods still return a fresh instance each call.
 */
public final class Frame {

    /** The buffer a freshly constructed frame views, before {@link #set} points it at a message. */
    private static final byte[] EMPTY = new byte[0];

    private boolean typed;
    private byte type;
    private byte[] buffer = EMPTY;
    private int offset;
    private int length;
    // Lazily created read cursor over the payload, re-pointed on each payloadReader() call so a reused
    // frame does not allocate a fresh PgReadBuffer per message (task 2).
    private @Nullable PgReadBuffer payloadReader;

    Frame() {}

    /** Re-points this frame at a framed message within {@code buffer}. */
    void set(boolean typed, byte type, byte[] buffer, int offset, int length) {
        if (buffer == null) {
            throw new NullPointerException("buffer");
        }
        if (offset < 0 || length < 0 || offset > buffer.length - length) {
            throw new IndexOutOfBoundsException("offset=" + offset + " length=" + length);
        }
        this.typed = typed;
        this.type = type;
        this.buffer = buffer;
        this.offset = offset;
        this.length = length;
    }

    /** Whether this frame carries a type byte (regular messages) or not (startup-phase messages). */
    public boolean typed() {
        return typed;
    }

    /** The message type byte, or {@code 0} for a typeless frame. */
    public byte type() {
        return type;
    }

    /** The shared accumulation buffer this frame views (valid only until the reader is next fed). */
    public byte[] buffer() {
        return buffer;
    }

    /** Start offset of the payload within {@link #buffer()}. */
    public int offset() {
        return offset;
    }

    /** Number of payload bytes. */
    public int length() {
        return length;
    }

    /** Number of payload bytes (length prefix value minus 4). */
    public int payloadLength() {
        return length;
    }

    /** Returns a big-endian read cursor over this frame's payload (a view of the shared buffer). */
    public PgReadBuffer payloadReader() {
        if (payloadReader == null) {
            payloadReader = new PgReadBuffer(buffer, offset, length);
        } else {
            payloadReader.reset(buffer, offset, length);
        }
        return payloadReader;
    }

    /**
     * A fresh copy of this frame's payload bytes. Use when the bytes must outlive the reader's
     * next feed; the hot decode path uses {@link #payloadReader()} and copies out per field instead.
     */
    public byte[] payload() {
        return Arrays.copyOfRange(buffer, offset, offset + length);
    }
}
