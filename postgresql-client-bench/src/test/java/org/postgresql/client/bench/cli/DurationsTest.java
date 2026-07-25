package org.postgresql.client.bench.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Duration parsing: units, a bare-number seconds default, and rejection of junk. */
class DurationsTest {

    @Test
    void parsesUnits() {
        assertEquals(30L * 1_000_000_000L, Durations.parseNanos("30s"));
        assertEquals(2L * 60 * 1_000_000_000L, Durations.parseNanos("2m"));
        assertEquals(1L * 3600 * 1_000_000_000L, Durations.parseNanos("1h"));
    }

    @Test
    void bareNumberIsSeconds() {
        assertEquals(5L * 1_000_000_000L, Durations.parseNanos("5"));
    }

    @Test
    void fractionalAndUppercaseAccepted() {
        assertEquals(1_500_000_000L, Durations.parseNanos("1.5s"));
        assertEquals(60L * 1_000_000_000L, Durations.parseNanos("1M"));
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> Durations.parseNanos(""));
        assertThrows(IllegalArgumentException.class, () -> Durations.parseNanos(null));
        assertThrows(IllegalArgumentException.class, () -> Durations.parseNanos("10x"));
        assertThrows(IllegalArgumentException.class, () -> Durations.parseNanos("abc"));
    }
}
