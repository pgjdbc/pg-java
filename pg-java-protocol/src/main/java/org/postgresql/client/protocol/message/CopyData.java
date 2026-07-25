package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * {@code CopyData} ('d'): one chunk of COPY payload. The wire form is identical in
 * both directions, so the same type serves a server-sent chunk (COPY OUT, decoded)
 * and a client-sent chunk (COPY IN, encoded).
 */
public record CopyData(byte[] data) implements BackendMessage, FrontendMessage {

    public static CopyData decode(PgReadBuffer payload) {
        return new CopyData(payload.readBytes(payload.remaining()));
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.COPY_DATA);
        writer.buffer().writeBytes(data);
        writer.endMessage();
    }
}
