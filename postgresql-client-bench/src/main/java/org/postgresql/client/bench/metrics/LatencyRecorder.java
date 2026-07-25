package org.postgresql.client.bench.metrics;

import org.HdrHistogram.Histogram;

/**
 * Per-thread latency recorder. Each worker owns one instance, so recording on
 * the hot path is allocation-free and lock-free. Histograms are merged into a
 * single aggregate only after the measured run completes.
 */
public final class LatencyRecorder {

    // Track from 1 nanosecond up to ~60 seconds with 3 significant digits.
    private static final long MAX_TRACKABLE_NANOS = 60L * 1_000_000_000L;
    private static final int SIGNIFICANT_DIGITS = 3;

    private final Histogram histogram;
    private long operations;
    private long errors;
    private long allocatedBytes = Allocation.UNSUPPORTED;

    public LatencyRecorder() {
        this.histogram = new Histogram(MAX_TRACKABLE_NANOS, SIGNIFICANT_DIGITS);
    }

    /** Record one timed unit. {@code ops} is the number of logical operations it covered. */
    public void record(long latencyNanos, int ops) {
        histogram.recordValue(clamp(latencyNanos));
        operations += ops;
    }

    /**
     * Record one timed unit in open-loop mode, correcting for coordinated
     * omission: if the measured service time exceeds the expected inter-arrival
     * interval, HdrHistogram back-fills the latencies of the requests that would
     * have queued behind it. {@code operations} still counts only real ops, so
     * throughput stays accurate while latency percentiles reflect queueing.
     */
    public void record(long latencyNanos, int ops, long expectedIntervalNanos) {
        if (expectedIntervalNanos > 0) {
            histogram.recordValueWithExpectedInterval(clamp(latencyNanos), expectedIntervalNanos);
        } else {
            histogram.recordValue(clamp(latencyNanos));
        }
        operations += ops;
    }

    private static long clamp(long latencyNanos) {
        if (latencyNanos < 1) {
            return 1;
        }
        return Math.min(latencyNanos, MAX_TRACKABLE_NANOS);
    }

    public void recordError() {
        errors++;
    }

    /**
     * Record the heap bytes this worker allocated during the measured loop, as a
     * delta captured by the runner around the hot path. {@link Allocation#UNSUPPORTED}
     * on a JVM without thread-allocation accounting.
     */
    public void recordAllocatedBytes(long bytes) {
        this.allocatedBytes = bytes;
    }

    public long allocatedBytes() {
        return allocatedBytes;
    }

    public Histogram histogram() {
        return histogram;
    }

    public long operations() {
        return operations;
    }

    public long errors() {
        return errors;
    }
}
