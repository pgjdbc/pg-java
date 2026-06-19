package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * {@code CopyDone} ('c'): the end of a COPY data stream. Empty payload, and identical
 * in both directions.
 */
public record CopyDone() implements BackendMessage, FrontendMessage {

    private static final CopyDone INSTANCE = new CopyDone();

    public static CopyDone decode() {
        return INSTANCE;
    }

    public static CopyDone instance() {
        return INSTANCE;
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.COPY_DONE);
        writer.endMessage();
    }
}
