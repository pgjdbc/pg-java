package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.core.transport.Transport;

/**
 * Pins N5.7 P6: {@link PgCopyInStream} coalesces small chunks into a buffered CopyData batch and
 * flushes once (at the size threshold or {@code done()}) rather than one write syscall per chunk,
 * without dropping or reordering any chunk. The counting transport records each flush as one write.
 */
class CopyInCoalescingTest {

    /** A {@link Transport} that counts {@code write} calls (one per {@code WireChannel.flush}). */
    private static final class CountingTransport implements Transport {
        private final Transport delegate;
        int writes;

        CountingTransport(Transport delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return delegate.read(buffer, offset, length);
        }

        @Override
        public void write(byte[] data, int offset, int length) {
            writes++;
            delegate.write(data, offset, length);
        }

        @Override
        public void flush() {
            delegate.flush();
        }

        @Override
        public boolean isOpen() {
            return delegate.isOpen();
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    private static CoreConnection connect(Transport transport) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        WireChannel channel = new WireChannel(transport, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void coalescesSmallChunksIntoASingleFlush() {
        List<byte[]> received = new ArrayList<>();
        MockServer server = new MockServer();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        server.onMessage((s, f) -> {
            switch ((char) f.type()) {
                case 'Q' -> s.send(BackendWire.copyInResponse(1)); // COPY t FROM STDIN
                case 'd' -> received.add(f.payload()); // a CopyData chunk
                case 'c' -> s.send(BackendWire.commandComplete("COPY 3"), BackendWire.readyForQuery('I'));
                default -> {
                    /* other frames need no response */
                }
            }
        });
        CountingTransport counting = new CountingTransport(server);
        CoreConnection connection = connect(counting);

        long rows;
        int writesAfterStart;
        try (PgCopyInStream in = connection.copyIn("COPY t FROM STDIN")) {
            writesAfterStart = counting.writes;
            in.write("1\n".getBytes(StandardCharsets.UTF_8));
            in.write("2\n".getBytes(StandardCharsets.UTF_8));
            in.write("3\n".getBytes(StandardCharsets.UTF_8));
            // Three chunks well under the 64 KiB threshold: buffered, not flushed per write.
            assertEquals(writesAfterStart, counting.writes, "small chunks must not flush per write");
            rows = in.done();
        }

        assertEquals(3, rows);
        // The three buffered chunks plus CopyDone left in exactly one additional flush.
        assertEquals(writesAfterStart + 1, counting.writes, "the buffered batch flushes once at done()");
        // Every chunk still arrived, intact and in order.
        assertEquals(3, received.size(), "each CopyData chunk keeps its own frame");
        assertArrayEquals("1\n".getBytes(StandardCharsets.UTF_8), received.get(0));
        assertArrayEquals("2\n".getBytes(StandardCharsets.UTF_8), received.get(1));
        assertArrayEquals("3\n".getBytes(StandardCharsets.UTF_8), received.get(2));
    }

    @Test
    void writeWithOffsetSendsTheSliceAndCopiesItSoTheBufferCanBeReused() {
        // Task 16: write(byte[], off, len) sends exactly the slice, and copies it out before returning,
        // so mutating the caller's buffer immediately afterwards must not change what was sent.
        List<byte[]> received = new ArrayList<>();
        MockServer server = new MockServer();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        server.onMessage((s, f) -> {
            switch ((char) f.type()) {
                case 'Q' -> s.send(BackendWire.copyInResponse(1));
                case 'd' -> received.add(f.payload());
                case 'c' -> s.send(BackendWire.commandComplete("COPY 1"), BackendWire.readyForQuery('I'));
                default -> {
                    /* other frames need no response */
                }
            }
        });
        CoreConnection connection = connect(new CountingTransport(server));

        try (PgCopyInStream in = connection.copyIn("COPY t FROM STDIN")) {
            byte[] buffer = "XXhelloXX".getBytes(StandardCharsets.US_ASCII);
            in.write(buffer, 2, 5); // "hello"
            java.util.Arrays.fill(buffer, (byte) 'Z'); // clobber the source before the batch flushes
            in.done();
        }

        assertEquals(1, received.size());
        assertArrayEquals("hello".getBytes(StandardCharsets.US_ASCII), received.get(0));
    }
}
