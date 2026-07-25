package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code FunctionCall} ('F'): invokes a function via the legacy fastpath
 * interface. The function OID, the argument format codes, the argument values (a
 * {@code null} element is SQL NULL), and the desired result format code.
 *
 * <p>Fastpath is primarily used for large-object functions; the message is included
 * for completeness alongside {@code FunctionCallResponse}.
 */
public record FunctionCall(int functionOid, int[] argumentFormatCodes, byte[][] arguments, int resultFormatCode)
        implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.FUNCTION_CALL);
        PgWriteBuffer buf = writer.buffer();
        buf.writeInt(functionOid);

        buf.writeShort(
                FrontendMessage.requireShortCount(argumentFormatCodes.length, "FunctionCall argument format code"));
        for (int format : argumentFormatCodes) {
            buf.writeShort(format);
        }

        buf.writeShort(FrontendMessage.requireShortCount(arguments.length, "FunctionCall argument"));
        for (byte[] argument : arguments) {
            if (argument == null) {
                buf.writeInt(-1);
            } else {
                buf.writeInt(argument.length);
                buf.writeBytes(argument);
            }
        }

        buf.writeShort(resultFormatCode);
        writer.endMessage();
    }
}
