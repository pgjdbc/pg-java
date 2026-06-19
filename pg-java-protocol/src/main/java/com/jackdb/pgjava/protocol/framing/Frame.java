package com.jackdb.pgjava.protocol.framing;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * One framed protocol message: an optional type byte plus its payload (the bytes
 * after the 4-byte length prefix).
 *
 * <p>Typed frames carry a message type tag (regular protocol messages, where
 * {@link #typed()} is true). Typeless frames are the startup-phase messages
 * (StartupMessage, SSLRequest, CancelRequest, GSSENCRequest) that have no type
 * byte, where {@link #typed()} is false and {@link #type()} is 0.
 *
 * <p>The payload excludes both the type byte and the length prefix. The array is
 * owned by this frame (the reader hands out a fresh copy per frame).
 */
public record Frame(boolean typed, byte type, byte[] payload) {

    public Frame {
        if (payload == null) {
            throw new NullPointerException("payload");
        }
    }

    /** Number of payload bytes (length prefix value minus 4). */
    public int payloadLength() {
        return payload.length;
    }

    /** Returns a big-endian read cursor over this frame's payload. */
    public PgReadBuffer payloadReader() {
        return new PgReadBuffer(payload);
    }
}
