package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * A frontend (client-to-server) protocol message that can encode itself onto a
 * {@link FrameWriter}.
 *
 * <p>Not yet {@code sealed}: the frontend set is built up across Phase 2, one group
 * per commit, and sealed at the encoder facade (C3.2).
 */
public interface FrontendMessage {

    /** Appends this message (with its frame header) to the writer. */
    void encode(FrameWriter writer);

    /** Convenience: encodes this message to a fresh byte array. */
    default byte[] toByteArray() {
        FrameWriter writer = new FrameWriter();
        encode(writer);
        return writer.toByteArray();
    }
}
