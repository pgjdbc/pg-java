package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import com.jackdb.pgjava.core.transport.ScriptedTransport;
import com.jackdb.pgjava.protocol.ProtocolEncoder;
import com.jackdb.pgjava.protocol.message.Flush;
import com.jackdb.pgjava.protocol.message.FrontendMessage;
import com.jackdb.pgjava.protocol.message.Sync;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link WireChannel#send} after the outbound path was switched to a reused encoder drained
 * straight to the transport (misc-improvements #7): the wire bytes must stay identical to a fresh
 * per-send encode, and the reused encoder must not leak bytes across sends.
 */
class WireChannelTest {

    @Test
    void sendWritesTheEncodedFrames() {
        ScriptedTransport transport = new ScriptedTransport();
        WireChannel channel = new WireChannel(transport, SizeLimits.defaults());

        channel.send(Sync.instance());

        assertArrayEquals(encoded(Sync.instance()), transport.writtenBytes());
    }

    @Test
    void batchedSendWritesAllFramesInOneWrite() {
        ScriptedTransport transport = new ScriptedTransport();
        WireChannel channel = new WireChannel(transport, SizeLimits.defaults());

        channel.send(Sync.instance(), Flush.instance());

        assertArrayEquals(encoded(Sync.instance(), Flush.instance()), transport.writtenBytes());
    }

    @Test
    void reusedEncoderDoesNotLeakBytesAcrossSends() {
        ScriptedTransport transport = new ScriptedTransport();
        WireChannel channel = new WireChannel(transport, SizeLimits.defaults());

        // A larger first batch grows the shared buffer; the shorter second send must reset it.
        channel.send(Sync.instance(), Flush.instance(), Sync.instance());
        transport.clearWritten();

        channel.send(Flush.instance());

        assertArrayEquals(encoded(Flush.instance()), transport.writtenBytes());
    }

    private static byte[] encoded(FrontendMessage... messages) {
        return new ProtocolEncoder().writeAll(messages).toByteArray();
    }
}
