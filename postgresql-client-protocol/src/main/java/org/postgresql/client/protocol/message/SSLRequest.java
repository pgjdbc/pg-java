package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Frontend {@code SSLRequest}: a typeless 8-byte message (length plus the SSL request
 * code) asking the server whether it will negotiate TLS before the startup handshake.
 */
public record SSLRequest() implements FrontendMessage {

    private static final SSLRequest INSTANCE = new SSLRequest();

    public static SSLRequest instance() {
        return INSTANCE;
    }

    @Override
    public void encode(FrameWriter writer) {
        writer.beginTypelessMessage();
        writer.buffer().writeInt(ProtocolConstants.SSL_REQUEST_CODE);
        writer.endMessage();
    }
}
