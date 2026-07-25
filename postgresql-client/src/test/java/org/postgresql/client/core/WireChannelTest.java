package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.ScriptedTransport;
import org.postgresql.client.core.transport.Transport;
import org.postgresql.client.protocol.ProtocolEncoder;
import org.postgresql.client.protocol.message.Flush;
import org.postgresql.client.protocol.message.FrontendMessage;
import org.postgresql.client.protocol.message.Sync;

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
    void fixedAritySendOverloadsMatchVarargsBytes() {
        // The 3- and 4-arg overloads avoid allocating a varargs array on the execute hot path; they
        // must still produce byte-for-byte the same frames as the varargs send.
        ScriptedTransport transport = new ScriptedTransport();
        WireChannel channel = new WireChannel(transport, SizeLimits.defaults());

        channel.send(Sync.instance(), Flush.instance(), Sync.instance());
        assertArrayEquals(encoded(Sync.instance(), Flush.instance(), Sync.instance()), transport.writtenBytes());

        transport.clearWritten();
        channel.send(Sync.instance(), Flush.instance(), Sync.instance(), Flush.instance());
        assertArrayEquals(
                encoded(Sync.instance(), Flush.instance(), Sync.instance(), Flush.instance()),
                transport.writtenBytes());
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

    @Test
    void flushRoutesTheWholeBatchThroughWriteAndFlush() {
        // After dropping the BufferedOutputStream, the channel drains the batch via the transport's
        // combined writeAndFlush (one lock, one visible write) rather than a separate write + flush. A
        // recording transport confirms the routing so a future refactor cannot silently split it back
        // into two calls (which would reintroduce the second lock the socket transports avoid).
        RecordingTransport transport = new RecordingTransport();
        WireChannel channel = new WireChannel(transport, SizeLimits.defaults());

        channel.send(Sync.instance(), Flush.instance());

        assertEquals(1, transport.writeAndFlushCalls, "the batch should be sent in one writeAndFlush");
        assertEquals(0, transport.writeCalls, "no bare write() should be used");
        assertEquals(0, transport.flushCalls, "no bare flush() should be used");
        assertArrayEquals(encoded(Sync.instance(), Flush.instance()), transport.written.toByteArray());
    }

    @Test
    void truncatePendingDropsOnlyMessagesAppendedAfterTheMark() {
        ScriptedTransport transport = new ScriptedTransport();
        WireChannel channel = new WireChannel(transport, SizeLimits.defaults());

        channel.beginSend();
        channel.append(Sync.instance());
        int mark = channel.pendingBytes();
        channel.append(Flush.instance());
        channel.truncatePending(mark);
        channel.append(Sync.instance());
        channel.flush();

        assertArrayEquals(encoded(Sync.instance(), Sync.instance()), transport.writtenBytes());
    }

    private static byte[] encoded(FrontendMessage... messages) {
        return new ProtocolEncoder().writeAll(messages).toByteArray();
    }

    /** Records which outbound method the channel used so the routing can be asserted directly. */
    private static final class RecordingTransport implements Transport {
        private final ByteArrayOutputStream written = new ByteArrayOutputStream();
        private int writeAndFlushCalls;
        private int writeCalls;
        private int flushCalls;

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return -1;
        }

        @Override
        public void write(byte[] data, int offset, int length) {
            writeCalls++;
            written.write(data, offset, length);
        }

        @Override
        public void flush() {
            flushCalls++;
        }

        @Override
        public void writeAndFlush(byte[] data, int offset, int length) {
            writeAndFlushCalls++;
            written.write(data, offset, length);
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {}
    }
}
