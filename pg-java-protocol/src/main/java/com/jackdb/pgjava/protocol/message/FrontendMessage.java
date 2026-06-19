package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.framing.FrameWriter;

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

    /** Appends this message (with its frame header) to the writer. */
    void encode(FrameWriter writer);

    /** Convenience: encodes this message to a fresh byte array. */
    default byte[] toByteArray() {
        FrameWriter writer = new FrameWriter();
        encode(writer);
        return writer.toByteArray();
    }
}
