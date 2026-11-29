package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.ProtocolDecoder;
import org.postgresql.client.protocol.ProtocolException;

class SizeLimitsTest {

    @Test
    void unlimitedDefaults() {
        SizeLimits limits = SizeLimits.unlimited();
        assertFalse(limits.limitsMessages());
        assertFalse(limits.limitsValues());
        assertDoesNotThrow(() -> limits.checkValueLength(5_000_000_000L));
    }

    @Test
    void defaultsBoundMessagesButNotValues() {
        SizeLimits limits = SizeLimits.defaults();
        assertTrue(limits.limitsMessages(), "the default must cap whole messages (M2)");
        assertFalse(limits.limitsValues());
        assertEquals(0x3FFFFFFEL + 4, limits.maxMessageLength());
    }

    @Test
    void valueLimitFailsFast() {
        SizeLimits limits = new SizeLimits(SizeLimits.UNLIMITED, 1024);
        assertTrue(limits.limitsValues());
        assertDoesNotThrow(() -> limits.checkValueLength(1024)); // at the limit is allowed
        assertThrows(PgException.class, () -> limits.checkValueLength(1025));
    }

    @Test
    void negativeLimitsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SizeLimits(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new SizeLimits(0, -1));
    }

    @Test
    void decoderHonorsMessageLimit() {
        SizeLimits limits = new SizeLimits(8, SizeLimits.UNLIMITED);
        ProtocolDecoder decoder = limits.newDecoder();
        decoder.feed(new byte[] {'D', 0, 0, 0, 20}); // declares length 20, over the cap
        assertThrows(ProtocolException.class, decoder::next);
    }

    @Test
    void decoderUnlimitedByDefault() {
        ProtocolDecoder decoder = SizeLimits.unlimited().newDecoder();
        // A large but well-formed message decodes fine: 'D' DataRow with 0 columns.
        decoder.feed(new byte[] {'D', 0, 0, 0, 6, 0, 0});
        assertDoesNotThrow(decoder::next);
    }
}
