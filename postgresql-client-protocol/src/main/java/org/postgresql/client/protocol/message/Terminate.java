package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.framing.FrameWriter;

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
