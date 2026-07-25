package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code CancelRequest}: a typeless message sent on a separate connection to
 * cancel an in-progress query. The cancel request code, the target backend's process
 * ID, and the secret key from its {@code BackendKeyData}.
 *
 * <p>The secret is written as the raw bytes received from {@code BackendKeyData}: a
 * fixed 4 bytes under protocol 3.0, a variable 4..256 bytes under 3.2, or an opaque
 * key inserted by middleware. The bytes are never reinterpreted, so the request stays
 * valid whatever produced the key (ADR-0004).
 */
public record CancelRequest(int processId, byte[] secretKey) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginTypelessMessage();
        PgWriteBuffer buf = writer.buffer();
        buf.writeInt(ProtocolConstants.CANCEL_REQUEST_CODE);
        buf.writeInt(processId);
        buf.writeBytes(secretKey);
        writer.endMessage();
    }
}
