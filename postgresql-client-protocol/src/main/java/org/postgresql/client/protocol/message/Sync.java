package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.framing.FrameWriter;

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
