package com.jackdb.pgjava.protocol.framing;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import java.util.Arrays;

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
 */
public record Frame(boolean typed, byte type, byte[] buffer, int offset, int length) {

    public Frame {
        if (buffer == null) {
            throw new NullPointerException("buffer");
        }
        if (offset < 0 || length < 0 || offset > buffer.length - length) {
            throw new IndexOutOfBoundsException("offset=" + offset + " length=" + length);
        }
    }

    /** Number of payload bytes (length prefix value minus 4). */
    public int payloadLength() {
        return length;
    }

    /** Returns a big-endian read cursor over this frame's payload (a view of the shared buffer). */
    public PgReadBuffer payloadReader() {
        return new PgReadBuffer(buffer, offset, length);
    }

    /**
     * A fresh copy of this frame's payload bytes. Use when the bytes must outlive the reader's
     * next feed; the hot decode path uses {@link #payloadReader()} and copies out per field instead.
     */
    public byte[] payload() {
        return Arrays.copyOfRange(buffer, offset, offset + length);
    }
}
