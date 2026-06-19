package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code Describe} ('D'): asks the server to describe a prepared statement
 * (yielding {@code ParameterDescription} + {@code RowDescription}) or a portal
 * (yielding {@code RowDescription}).
 */
public record Describe(StatementOrPortal target, String name) implements FrontendMessage {

    public static Describe statement(String name) {
        return new Describe(StatementOrPortal.STATEMENT, name);
    }

    public static Describe portal(String name) {
        return new Describe(StatementOrPortal.PORTAL, name);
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
