package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code Describe} ('D'): asks the server to describe a prepared statement
 * (yielding {@code ParameterDescription} + {@code RowDescription}) or a portal
 * (yielding {@code RowDescription}).
 */
public record Describe(StatementOrPortal target, String name) implements FrontendMessage {

    /**
     * The {@code Describe} for the unnamed portal, sent on every extended-query execute.
     * Cached because the message is immutable and the unnamed portal is by far the hottest
     * target, so the hot path references this instead of allocating a record per execute.
     */
    public static final Describe UNNAMED_PORTAL = new Describe(StatementOrPortal.PORTAL, "");

    public static Describe statement(String name) {
        return new Describe(StatementOrPortal.STATEMENT, name);
    }

    public static Describe portal(String name) {
        return name.isEmpty() ? UNNAMED_PORTAL : new Describe(StatementOrPortal.PORTAL, name);
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.DESCRIBE);
        PgWriteBuffer buf = writer.buffer();
        buf.writeByte(target.code());
        buf.writeCString(name);
        writer.endMessage();
    }
}
