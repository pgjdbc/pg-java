package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code CopyFail} ('f'): aborts an in-progress {@code COPY ... FROM STDIN},
 * causing the server to raise an error carrying the given message.
 */
public record CopyFail(String message) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.COPY_FAIL);
        writer.buffer().writeCString(message);
        writer.endMessage();
    }
}
