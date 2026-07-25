package org.postgresql.client.core.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards the outbound-buffering decision behind the {@link Transport#writeAndFlush} contract: the
 * driver drains a whole encoded batch per flush, so the transports write straight to the raw socket
 * stream (no {@code BufferedOutputStream}) and expose one combined write-and-flush that takes the
 * write lock once. This covers the default composition used by in-memory/mock transports and adds a
 * source-level regression guard so the pinning/overhead-prone buffering wrapper cannot creep back in.
 */
class TransportBufferingTest {

    @Test
    void defaultWriteAndFlushComposesWriteThenFlush() {
        RecordingTransport transport = new RecordingTransport();

        transport.writeAndFlush(new byte[] {1, 2, 3});

        assertEquals(List.of("write", "flush"), transport.calls, "default should write then flush, in order");
        assertArrayEquals(new byte[] {1, 2, 3}, transport.written());
    }

    @Test
    void defaultWriteAndFlushHonorsOffsetAndLength() {
        RecordingTransport transport = new RecordingTransport();

        transport.writeAndFlush(new byte[] {9, 1, 2, 3, 9}, 1, 3);

        assertEquals(List.of("write", "flush"), transport.calls);
        assertArrayEquals(new byte[] {1, 2, 3}, transport.written());
    }

    @Test
    void noTransportSourceWrapsOutputInBufferedOutputStream() {
        // The socket transports intentionally do not use BufferedOutputStream: its synchronized
        // write/flush would pin a virtual thread (ADR-0001) and it only adds a copy since the driver
        // already batches. Fail if the wrapper is imported or instantiated again anywhere in the
        // transport package (the explanatory comments still name it, so match only real usage).
        Path transportDir =
                reactorRoot().resolve("postgresql-client/src/main/java/org/postgresql/client/core/transport");
        assertTrue(Files.isDirectory(transportDir), "expected transport source directory at " + transportDir);

        List<String> offenders = new ArrayList<>();
        List<Path> scanned = new ArrayList<>();
        try (Stream<Path> files = Files.walk(transportDir)) {
            files.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .forEach(file -> {
                        scanned.add(file);
                        String text = read(file);
                        if (text.contains("import java.io.BufferedOutputStream")
                                || text.contains("new BufferedOutputStream")) {
                            offenders.add(transportDir.relativize(file).toString());
                        }
                    });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        assertTrue(scanned.size() > 3, "expected to scan the transport sources, found only " + scanned.size());
        assertTrue(
                offenders.isEmpty(),
                () -> "transport sources must not wrap output in a BufferedOutputStream (pinning/overhead): "
                        + String.join(", ", offenders));
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Walks up to the reactor root (the dir containing postgresql-client and a pom.xml). */
    private static Path reactorRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (Path candidate = dir; candidate != null; candidate = candidate.getParent()) {
            if (Files.isDirectory(candidate.resolve("postgresql-client"))
                    && Files.isRegularFile(candidate.resolve("pom.xml"))) {
                return candidate;
            }
        }
        Path parent = dir.getParent();
        if (parent != null && Files.isRegularFile(parent.resolve("pom.xml"))) {
            return parent;
        }
        return dir;
    }

    /** A minimal transport that records the order of the outbound calls the default routes through. */
    private static final class RecordingTransport implements Transport {
        private final List<String> calls = new ArrayList<>();
        private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();

        byte[] written() {
            return out.toByteArray();
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return -1;
        }

        @Override
        public void write(byte[] data, int offset, int length) {
            calls.add("write");
            out.write(data, offset, length);
        }

        @Override
        public void flush() {
            calls.add("flush");
        }

        @Override
        public boolean isOpen() {
            return true;
        }

        @Override
        public void close() {}
    }
}
