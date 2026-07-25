package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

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
        BindValues parameterValues,
        int[] resultFormatCodes)
        implements FrontendMessage {

    /** Convenience overload for pre-encoded parameter values (a {@code null} element is SQL NULL). */
    public Bind(
            String portalName,
            String statementName,
            int[] parameterFormatCodes,
            byte[][] parameterValues,
            int[] resultFormatCodes) {
        this(
                portalName,
                statementName,
                parameterFormatCodes,
                BindValues.ofByteArrays(parameterValues),
                resultFormatCodes);
    }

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

        int count = parameterValues.count();
        buf.writeShort(FrontendMessage.requireShortCount(count, "Bind parameter"));
        for (int i = 0; i < count; i++) {
            parameterValues.writeValue(i, buf);
        }

        buf.writeShort(FrontendMessage.requireShortCount(resultFormatCodes.length, "Bind result format code"));
        for (int format : resultFormatCodes) {
            buf.writeShort(format);
        }
        writer.endMessage();
    }
}
