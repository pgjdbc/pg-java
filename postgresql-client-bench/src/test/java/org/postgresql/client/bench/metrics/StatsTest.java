package org.postgresql.client.bench.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Aggregation math: throughput over wall time, op/error totals, and bytes/op. */
class StatsTest {

    @Test
    void throughputAndTotalsAggregateAcrossRecorders() {
        LatencyRecorder a = new LatencyRecorder();
        LatencyRecorder b = new LatencyRecorder();
        for (int i = 0; i < 100; i++) {
            a.record(1_000L, 1);
            b.record(2_000L, 1);
        }
        a.recordError();
        a.recordAllocatedBytes(100_000L);
        b.recordAllocatedBytes(300_000L);

        // 200 ops over 2 seconds -> 100 ops/sec.
        Stats s = Stats.from(List.of(a, b), 2_000_000_000L);

        assertEquals(200L, s.totalOps);
        assertEquals(1L, s.errors);
        assertEquals(100.0, s.throughputPerSec, 0.0001);
        assertEquals(400_000L, s.allocatedBytes);
        assertEquals(2_000.0, s.bytesPerOp, 0.0001); // 400000 bytes / 200 ops
        assertTrue(s.p50Micros > 0.0);
        assertTrue(s.maxMicros >= s.p99Micros);
    }

    @Test
    void allocationUnsupportedWhenAnyRecorderLacksIt() {
        LatencyRecorder a = new LatencyRecorder();
        a.record(1_000L, 1);
        // No recordAllocatedBytes: stays UNSUPPORTED.
        Stats s = Stats.from(List.of(a), 1_000_000_000L);
        assertEquals(Allocation.UNSUPPORTED, s.allocatedBytes);
        assertEquals((double) Allocation.UNSUPPORTED, s.bytesPerOp, 0.0001);
    }

    @Test
    void zeroElapsedYieldsZeroThroughput() {
        LatencyRecorder a = new LatencyRecorder();
        a.record(1_000L, 5);
        Stats s = Stats.from(List.of(a), 0L);
        assertEquals(0.0, s.throughputPerSec, 0.0001);
        assertEquals(5L, s.totalOps);
    }
}
