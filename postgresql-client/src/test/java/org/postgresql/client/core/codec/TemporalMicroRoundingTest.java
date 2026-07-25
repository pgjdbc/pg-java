package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/**
 * Timestamp parameters round to PostgreSQL's microsecond resolution half-up, matching what the
 * server does to a finer-grained literal: a bound {@code Instant.now()} with nanosecond precision
 * must read back as the server would have stored it (Hibernate-suite AutoZonedTest and the
 * writeThenRead family caught the truncation as a run-to-run 1-microsecond flap).
 */
class TemporalMicroRoundingTest {

    @Test
    void halfAndAboveRoundsUp() {
        LocalDateTime base = LocalDateTime.of(2026, 7, 22, 12, 0, 0, 732_213_500);
        assertEquals(732_214_000, TemporalCodecs.roundToMicros(base).getNano());
        assertEquals(
                732_213_000,
                TemporalCodecs.roundToMicros(base.withNano(732_213_499)).getNano());
    }

    @Test
    void carryPropagatesAcrossSecondAndDayBoundaries() {
        LocalDateTime endOfDay = LocalDateTime.of(2026, 7, 22, 23, 59, 59, 999_999_500);
        assertEquals(LocalDateTime.of(2026, 7, 23, 0, 0), TemporalCodecs.roundToMicros(endOfDay));
    }

    @Test
    void exactMicrosAndSentinelsPassThrough() {
        LocalDateTime exact = LocalDateTime.of(2026, 7, 22, 12, 0, 0, 123_456_000);
        assertSame(exact, TemporalCodecs.roundToMicros(exact));
        assertSame(LocalDateTime.MAX, TemporalCodecs.roundToMicros(LocalDateTime.MAX));
        assertSame(LocalDateTime.MIN, TemporalCodecs.roundToMicros(LocalDateTime.MIN));
    }

    @Test
    void offsetVariantRoundsTheSameWay() {
        OffsetDateTime base = OffsetDateTime.of(2026, 7, 22, 12, 0, 0, 999_999_500, ZoneOffset.ofHours(2));
        assertEquals(
                OffsetDateTime.of(2026, 7, 22, 12, 0, 1, 0, ZoneOffset.ofHours(2)), TemporalCodecs.roundToMicros(base));
        assertSame(OffsetDateTime.MAX, TemporalCodecs.roundToMicros(OffsetDateTime.MAX));
    }
}
