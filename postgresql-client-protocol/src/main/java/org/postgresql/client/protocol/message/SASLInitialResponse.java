package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code SASLInitialResponse} ('p'): selects a SASL mechanism and carries the
 * client's first message. The mechanism name (C string), an int32 response length
 * (-1 if there is no initial response), then the response bytes.
 *
 * @param mechanism the chosen SASL mechanism (for example {@code SCRAM-SHA-256})
 * @param initialResponse the client-first-message bytes, or {@code null} for none
 */
public record SASLInitialResponse(String mechanism, byte[] initialResponse) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.PASSWORD);
        PgWriteBuffer buf = writer.buffer();
        buf.writeCString(mechanism);
        if (initialResponse == null) {
            buf.writeInt(-1);
        } else {
            buf.writeInt(initialResponse.length);
            buf.writeBytes(initialResponse);
        }
        writer.endMessage();
    }
}
