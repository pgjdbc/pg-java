package org.postgresql.client.protocol.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.postgresql.client.protocol.ProtocolDecoder;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

class WireCorpusTest {

    @Test
    void manifestLoadsAndIsNonEmpty() {
        assertFalse(WireCorpus.entries().isEmpty());
    }

    @Test
    void corpusCoversTheRequiredCategories() {
        Set<String> categories =
                WireCorpus.entries().stream().map(WireCorpus.Entry::category).collect(Collectors.toSet());
        // The corpus must cover startup/auth, simple query, the extended-query acks, COPY, error, and
        // malformed paths, and include both protocol 3.0 and 3.2 startup fixtures (ADR-0003, ADR-0004).
        assertTrue(categories.containsAll(
                Set.of("startup", "auth", "simple-query", "extended-query", "copy", "error", "malformed")));

        List<String> files =
                WireCorpus.entries().stream().map(WireCorpus.Entry::file).toList();
        assertTrue(files.contains("frontend/startup-3.0.hex"));
        assertTrue(files.contains("frontend/startup-3.2.hex"));
    }

    @TestFactory
    List<DynamicTest> everyFixtureFramesAsDeclared() {
        return WireCorpus.entries().stream()
                .map(entry -> DynamicTest.dynamicTest(entry.file(), () -> checkFraming(entry)))
                .toList();
    }

    private static void checkFraming(WireCorpus.Entry entry) {
        FrameReader reader = new FrameReader();
        reader.feed(entry.bytes());

        if (!entry.valid()) {
            // Malformed fixtures must be rejected, not silently framed.
            assertThrows(ProtocolException.class, () -> pull(reader, entry.typed()));
            return;
        }

        Frame frame = pull(reader, entry.typed());
        assertNotNull(frame, () -> "fixture did not yield a complete frame: " + entry.file());
        assertEquals(entry.typed(), frame.typed());
        if (entry.typeByte() >= 0) {
            assertEquals((byte) entry.typeByte(), frame.type(), () -> "wrong type byte for " + entry.file());
        }
        assertEquals(0, reader.available(), () -> "trailing bytes after frame in " + entry.file());
    }

    private static Frame pull(FrameReader reader, boolean typed) {
        return typed ? reader.nextTypedFrame() : reader.nextTypelessFrame();
    }

    /**
     * Every valid backend fixture decodes to a message, not just a frame. The captured ones are a
     * real server's own bytes (see the corpus README), so this is the one place the decoders are
     * checked against input nothing in this repo produced -- a decoder bug cannot agree with itself
     * here the way it can against our own encoder.
     */
    @TestFactory
    List<DynamicTest> everyBackendFixtureDecodes() {
        return WireCorpus.entries().stream()
                .filter(WireCorpus.Entry::valid)
                .filter(entry -> entry.file().startsWith("backend/"))
                .map(entry -> DynamicTest.dynamicTest(entry.file(), () -> {
                    FrameReader reader = new FrameReader();
                    reader.feed(entry.bytes());
                    Frame frame = reader.nextTypedFrame();
                    assertNotNull(frame, () -> "no frame from " + entry.file());
                    assertNotNull(ProtocolDecoder.decode(frame), () -> "no message decoded from " + entry.file());
                }))
                .toList();
    }
}
