package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code SASLResponse} ('p'): a subsequent SASL exchange message. The entire
 * message body is the opaque SASL data, with no mechanism name or length prefix.
 */
public record SASLResponse(byte[] data) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.PASSWORD);
        writer.buffer().writeBytes(data);
        writer.endMessage();
    }
}
