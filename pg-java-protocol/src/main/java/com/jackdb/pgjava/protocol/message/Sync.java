package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code Sync} ('S'): closes the current extended-query transaction block,
 * causing the server to issue {@code ReadyForQuery}. Empty body.
 */
public record Sync() implements FrontendMessage {

    private static final Sync INSTANCE = new Sync();

    public static Sync instance() {
        return INSTANCE;
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.SYNC);
        writer.endMessage();
    }
}
