package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code Close} ('C'): closes a prepared statement or a portal, releasing its
 * server-side resources. Acknowledged with {@code CloseComplete}.
 */
public record Close(StatementOrPortal target, String name) implements FrontendMessage {

    public static Close statement(String name) {
        return new Close(StatementOrPortal.STATEMENT, name);
    }

    public static Close portal(String name) {
        return new Close(StatementOrPortal.PORTAL, name);
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.CLOSE);
        PgWriteBuffer buf = writer.buffer();
        buf.writeByte(target.code());
        buf.writeCString(name);
        writer.endMessage();
    }
}
