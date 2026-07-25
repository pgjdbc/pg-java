package org.postgresql.client.protocol;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Random;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;
import org.postgresql.client.protocol.framing.FrameWriter;

/**
 * Property/fuzz tests asserting that the decoder treats all server bytes as untrusted:
 * malformed input only ever surfaces as {@link ProtocolException}, never as another
 * runtime exception, and never over-allocates or hangs (ADR-0003, ADR-0008).
 *
 * <p>Randomness is a seeded {@link Random} so failures reproduce deterministically (no
 * dedicated property-testing dependency, by project decision).
 */
class FuzzDecodeTest {

    private static final byte[] BACKEND_TYPES = {
        'R', 'K', '2', '3', 'C', 'd', 'c', 'G', 'H', 'W', 'D', 'I', 'E', 'V', 'v', 'n', 'N', 'A', 't', 'S', '1', 's',
        'Z', 'T'
    };

    /** Feeds random byte streams; only ProtocolException is acceptable. */
    @Test
    void randomStreamsNeverThrowUnexpectedly() {
        for (long seed = 1; seed <= 20; seed++) {
            Random random = new Random(seed);
            for (int iter = 0; iter < 2000; iter++) {
                byte[] data = new byte[random.nextInt(260)];
                random.nextBytes(data);
                // A bounded cap guarantees no gigabyte allocation from a hostile length.
                ProtocolDecoder decoder = new ProtocolDecoder(8192);
                decoder.feed(data);
                drain(decoder);
            }
        }
    }

    /** Wraps random payloads behind every known type byte; decoders must stay robust. */
    @Test
    void randomPayloadsPerKnownTypeNeverThrowUnexpectedly() {
        Random random = new Random(42);
        for (byte type : BACKEND_TYPES) {
            for (int iter = 0; iter < 300; iter++) {
                byte[] payload = new byte[random.nextInt(64)];
                random.nextBytes(payload);
                FrameReader reader = new FrameReader();
                reader.feed(FrameWriter.framed(type, payload));
                Frame frame = reader.nextTypedFrame();
                try {
                    ProtocolDecoder.decode(frame);
                } catch (ProtocolException expected) {
                    // Acceptable: malformed payload for this type.
                } catch (Throwable unexpected) {
                    throw new AssertionError(
                            "type 0x" + Integer.toHexString(type & 0xFF) + " threw " + unexpected, unexpected);
                }
            }
        }
    }

    /** A huge declared length with no body must wait (return null), not allocate it. */
    @Test
    void oversizedDeclaredLengthDoesNotAllocate() {
        ProtocolDecoder unlimited = new ProtocolDecoder();
        // 'D' with a claimed length near 1 GiB, but only the 5-byte header is fed.
        unlimited.feed(new byte[] {'D', 0x3F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        assertNull(unlimited.next());
    }

    /**
     * A typed frame declaring length 0x7FFFFFFF under a genuinely UNLIMITED cap must fail fast: the
     * total frame length (1 + 0x7FFFFFFF) would overflow a signed int, so the reader must reject it
     * rather than allocate a ~2 GiB payload from a 5-byte header (N2.10).
     */
    @Test
    void overflowingDeclaredLengthUnderUnlimitedCapDoesNotAllocate() {
        ProtocolDecoder unlimited = new ProtocolDecoder(FrameReader.UNLIMITED);
        unlimited.feed(new byte[] {'D', (byte) 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        assertThrows(ProtocolException.class, unlimited::next);
    }

    private static void drain(ProtocolDecoder decoder) {
        try {
            while (decoder.next() != null) {
                // keep pulling until the buffer is exhausted
            }
        } catch (ProtocolException expected) {
            // Acceptable: malformed framing or payload.
        } catch (Throwable unexpected) {
            fail("decoder threw an unexpected exception: " + unexpected, unexpected);
        }
    }
}
