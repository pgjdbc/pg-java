package org.postgresql.client.protocol.message;

import java.util.List;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code StartupMessage}: the first message a client sends (no type byte).
 * An int32 protocol version followed by run-time parameter name/value pairs and a
 * terminating zero byte.
 *
 * <p>Parameters are written in the given order (callers conventionally send
 * {@code user} first, then {@code database} and any session settings such as
 * {@code client_encoding}; ADR-0011).
 */
public record StartupMessage(int protocolVersion, List<Parameter> parameters) implements FrontendMessage {

    /** One startup parameter: a name and its value. */
    public record Parameter(String name, String value) {}

    @Override
    public void encode(FrameWriter writer) {
        writer.beginTypelessMessage();
        PgWriteBuffer buf = writer.buffer();
        buf.writeInt(protocolVersion);
        for (Parameter parameter : parameters) {
            buf.writeCString(parameter.name());
            buf.writeCString(parameter.value());
        }
        buf.writeByte(0);
        writer.endMessage();
    }
}
