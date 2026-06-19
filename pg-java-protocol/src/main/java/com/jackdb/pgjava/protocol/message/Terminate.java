package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code Terminate} ('X'): a graceful connection shutdown request. Empty body.
 */
public record Terminate() implements FrontendMessage {

    private static final Terminate INSTANCE = new Terminate();

    public static Terminate instance() {
        return INSTANCE;
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.TERMINATE);
        writer.endMessage();
    }
}
