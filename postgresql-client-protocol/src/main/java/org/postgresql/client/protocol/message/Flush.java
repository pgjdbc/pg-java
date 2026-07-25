package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.framing.FrameWriter;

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
