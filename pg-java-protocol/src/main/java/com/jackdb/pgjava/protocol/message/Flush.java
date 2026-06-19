package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code Flush} ('H'): asks the server to flush its output buffer without
 * ending the extended-query transaction block (unlike {@code Sync}). Empty body.
 */
public record Flush() implements FrontendMessage {

    private static final Flush INSTANCE = new Flush();

    public static Flush instance() {
        return INSTANCE;
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.FLUSH);
        writer.endMessage();
    }
}
