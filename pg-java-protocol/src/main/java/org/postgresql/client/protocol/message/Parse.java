package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code Parse} ('P'): prepares a statement. The destination statement name
 * (empty for the unnamed statement), the query SQL, and the OIDs of parameter types
 * the client wants to pre-specify (0 leaves a type to be inferred by the server).
 */
public record Parse(String statementName, String sql, int[] parameterTypeOids) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.PARSE);
        PgWriteBuffer buf = writer.buffer();
        buf.writeCString(statementName);
        buf.writeCString(sql);
        buf.writeShort(FrontendMessage.requireShortCount(parameterTypeOids.length, "Parse parameter type OID"));
        for (int oid : parameterTypeOids) {
            buf.writeInt(oid);
        }
        writer.endMessage();
    }
}
