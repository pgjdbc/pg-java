package com.jackdb.pgjava.protocol.message;

/**
 * {@code CopyDone} ('c'): the end of a COPY data stream. Empty payload, and identical
 * in both directions (the frontend encoder is added in C2.12).
 */
public record CopyDone() implements BackendMessage {

    private static final CopyDone INSTANCE = new CopyDone();

    public static CopyDone decode() {
        return INSTANCE;
    }
}
