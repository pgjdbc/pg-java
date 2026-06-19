package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.framing.FrameWriter;

/**
 * Frontend {@code Query} ('Q'): a simple-protocol query. A single C string holding
 * one or more SQL statements separated by semicolons.
 */
public record Query(String sql) implements FrontendMessage {

    @Override
    public void encode(FrameWriter writer) {
        writer.beginMessage(MessageType.Frontend.QUERY);
        writer.buffer().writeCString(sql);
        writer.endMessage();
    }
}
