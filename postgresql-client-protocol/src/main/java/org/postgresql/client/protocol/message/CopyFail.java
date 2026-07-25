package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code CopyFail} ('f'): aborts an in-progress {@code COPY ... FROM STDIN},
 * causing the server to raise an error carrying the given message.
 */
public record CopyFail(String message) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.COPY_FAIL);
        writer.buffer().writeCString(message);
        writer.endMessage();
    }
}
