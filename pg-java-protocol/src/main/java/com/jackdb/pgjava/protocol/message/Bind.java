package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.buffer.PgWriteBuffer;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code Bind} ('B'): binds parameter values to a prepared statement to
 * create a portal. The destination portal name (empty for the unnamed portal), the
 * source statement name, the parameter format codes, the parameter values (a
 * {@code null} element is SQL NULL), and the desired result-column format codes.
 *
 * <p>A format-code array of length 0 means "all text"; length 1 means "apply this one
 * code to every value/column"; otherwise it must match the value/column count.
 */
public record Bind(
        String portalName,
        String statementName,
        int[] parameterFormatCodes,
        byte[][] parameterValues,
        int[] resultFormatCodes)
        implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.BIND);
        PgWriteBuffer buf = writer.buffer();
        buf.writeCString(portalName);
        buf.writeCString(statementName);

        buf.writeShort(FrontendMessage.requireShortCount(parameterFormatCodes.length, "Bind parameter format code"));
        for (int format : parameterFormatCodes) {
            buf.writeShort(format);
        }

        buf.writeShort(FrontendMessage.requireShortCount(parameterValues.length, "Bind parameter"));
        for (byte[] value : parameterValues) {
            if (value == null) {
                buf.writeInt(-1);
            } else {
                buf.writeInt(value.length);
                buf.writeBytes(value);
            }
        }

        buf.writeShort(FrontendMessage.requireShortCount(resultFormatCodes.length, "Bind result format code"));
        for (int format : resultFormatCodes) {
            buf.writeShort(format);
        }
        writer.endMessage();
    }
}
