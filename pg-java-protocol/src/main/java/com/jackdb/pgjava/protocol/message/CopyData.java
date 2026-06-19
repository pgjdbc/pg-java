package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * {@code CopyData} ('d'): one chunk of COPY payload. The wire form is identical in
 * both directions, so the same type serves a server-sent chunk (COPY OUT) and a
 * client-sent chunk (COPY IN); the frontend encoder is added with the other frontend
 * COPY messages (C2.12).
 */
public record CopyData(byte[] data) implements BackendMessage {

    public static CopyData decode(PgReadBuffer payload) {
        return new CopyData(payload.readBytes(payload.remaining()));
    }
}
