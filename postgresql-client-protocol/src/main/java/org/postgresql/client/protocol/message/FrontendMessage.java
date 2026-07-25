package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * A frontend (client-to-server) protocol message that can encode itself onto a
 * {@link FrameWriter}.
 *
 * <p>Sealed over the full frontend message set. {@link CopyData} and {@link CopyDone}
 * also implement {@link BackendMessage}: their wire form is the same in both directions.
 */
public sealed interface FrontendMessage
        permits Bind,
                CancelRequest,
                Close,
                CopyData,
                CopyDone,
                CopyFail,
                Describe,
                Execute,
                Flush,
                FunctionCall,
                Parse,
                PasswordMessage,
                Query,
                SASLInitialResponse,
                SASLResponse,
                SSLRequest,
                StartupMessage,
                Sync,
                Terminate {

    /** The largest value a protocol 16-bit unsigned count field can carry (0..65535). */
    int MAX_SHORT_COUNT = 0xFFFF;

    /** Appends this message (with its frame header) to the writer. */
    void encode(FrameWriter writer);

    /**
     * Validates that a protocol 16-bit count field fits in an unsigned short (0..65535)
     * and returns it. A count outside that range would be silently truncated to its low
     * 16 bits on the wire, producing a malformed frame; this fails fast instead.
     *
     * @param count the count to write into a 16-bit field
     * @param field a short human-readable name of the field, for the error message
     * @return {@code count}, unchanged, when it is in range
     * @throws IllegalArgumentException if {@code count} is negative or exceeds 65535
     */
    static int requireShortCount(int count, String field) {
        if (count < 0 || count > MAX_SHORT_COUNT) {
            throw new IllegalArgumentException(
                    field + " count " + count + " does not fit the protocol 16-bit field (0.." + MAX_SHORT_COUNT + ")");
        }
        return count;
    }

    /** Convenience: encodes this message to a fresh byte array. */
    default byte[] toByteArray() {
        FrameWriter writer = new FrameWriter();
        encode(writer);
        return writer.toByteArray();
    }
}
