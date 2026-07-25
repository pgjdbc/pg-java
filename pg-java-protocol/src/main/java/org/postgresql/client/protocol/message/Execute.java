package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code Execute} ('E'): runs a portal. The portal name (empty for the
 * unnamed portal) and a maximum row count; 0 means return all rows, while a positive
 * limit bounds the batch and may yield {@code PortalSuspended} (ADR-0005).
 */
public record Execute(String portalName, int maxRows) implements FrontendMessage {

    /**
     * The {@code Execute} for the unnamed portal with no row limit, sent on every unbounded
     * extended-query execute. Cached because the message is immutable and this is the hottest
     * shape, so the hot path references this instead of allocating a record per execute.
     */
    public static final Execute UNNAMED_UNLIMITED = new Execute("", 0);

    /** Executes the named portal with no row limit. */
    public static Execute unlimited(String portalName) {
        return portalName.isEmpty() ? UNNAMED_UNLIMITED : new Execute(portalName, 0);
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.EXECUTE);
        PgWriteBuffer buf = writer.buffer();
        buf.writeCString(portalName);
        buf.writeInt(maxRows);
        writer.endMessage();
    }
}
