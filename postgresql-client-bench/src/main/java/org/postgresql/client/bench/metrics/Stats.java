package org.postgresql.client.bench.metrics;

import java.util.List;
import org.HdrHistogram.Histogram;

/**
 * Aggregated, immutable statistics for a single measured workload run. All
 * latency figures are in microseconds; throughput is operations per second.
 */
public final class Stats {

    public final long totalOps;
    public final long errors;
    public final double elapsedSeconds;
    public final double throughputPerSec;

    /** Total heap bytes allocated during the measured loop, or {@link Allocation#UNSUPPORTED}. */
    public final long allocatedBytes;
    /** Allocated bytes per logical op, or {@link Allocation#UNSUPPORTED} if unavailable. */
    public final double bytesPerOp;

    public final double meanMicros;
    public final double p50Micros;
    public final double p90Micros;
    public final double p99Micros;
    public final double p999Micros;
    public final double maxMicros;

    private Stats(
            long totalOps,
            long errors,
            double elapsedSeconds,
            double throughputPerSec,
            long allocatedBytes,
            double bytesPerOp,
            double meanMicros,
            double p50Micros,
            double p90Micros,
            double p99Micros,
            double p999Micros,
            double maxMicros) {
        this.totalOps = totalOps;
        this.errors = errors;
        this.elapsedSeconds = elapsedSeconds;
        this.throughputPerSec = throughputPerSec;
        this.allocatedBytes = allocatedBytes;
        this.bytesPerOp = bytesPerOp;
        this.meanMicros = meanMicros;
        this.p50Micros = p50Micros;
        this.p90Micros = p90Micros;
        this.p99Micros = p99Micros;
        this.p999Micros = p999Micros;
        this.maxMicros = maxMicros;
    }

    /** Merge the per-thread recorders and compute aggregate stats over the elapsed wall time. */
    public static Stats from(List<LatencyRecorder> recorders, long elapsedNanos) {
        Histogram merged = new Histogram(3);
        long totalOps = 0;
        long errors = 0;
        long allocated = 0;
        boolean allocSupported = true;
        for (LatencyRecorder r : recorders) {
            merged.add(r.histogram());
            totalOps += r.operations();
            errors += r.errors();
            long a = r.allocatedBytes();
            if (a == Allocation.UNSUPPORTED) {
                allocSupported = false;
            } else {
                allocated += a;
            }
        }

        double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
        double throughput = elapsedSeconds > 0 ? totalOps / elapsedSeconds : 0.0;

        long allocatedBytes = allocSupported ? allocated : Allocation.UNSUPPORTED;
        double bytesPerOp =
                !allocSupported ? Allocation.UNSUPPORTED : (totalOps > 0 ? (double) allocated / totalOps : 0.0);

        return new Stats(
                totalOps,
                errors,
                elapsedSeconds,
                throughput,
                allocatedBytes,
                bytesPerOp,
                merged.getMean() / 1000.0,
                merged.getValueAtPercentile(50.0) / 1000.0,
                merged.getValueAtPercentile(90.0) / 1000.0,
                merged.getValueAtPercentile(99.0) / 1000.0,
                merged.getValueAtPercentile(99.9) / 1000.0,
                merged.getMaxValue() / 1000.0);
    }
}
