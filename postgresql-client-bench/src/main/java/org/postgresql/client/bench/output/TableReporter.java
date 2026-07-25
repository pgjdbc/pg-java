package org.postgresql.client.bench.output;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.postgresql.client.bench.core.RunResult;
import org.postgresql.client.bench.metrics.Allocation;
import org.postgresql.client.bench.metrics.Stats;

/** Human-readable fixed-width table written to a {@link PrintStream}. */
public final class TableReporter implements Reporter {

    private final PrintStream out;

    public TableReporter(PrintStream out) {
        this.out = out;
    }

    @Override
    public void report(Map<String, String> environment, List<RunResult> results) {
        out.println("=== postgresql-client-bench results ===");
        for (Map.Entry<String, String> e : environment.entrySet()) {
            out.printf(Locale.ROOT, "  %-18s %s%n", e.getKey() + ":", e.getValue());
        }
        out.println();

        // Group by workload (preserving order) so we can print a per-workload
        // summary when there is more than one measured phase (--repeat > 1).
        Map<String, List<RunResult>> byWorkload = new LinkedHashMap<>();
        for (RunResult r : results) {
            byWorkload.computeIfAbsent(r.workload, k -> new ArrayList<>()).add(r);
        }
        boolean anyRepeats = byWorkload.values().stream().anyMatch(l -> l.size() > 1);

        String labelHeader = anyRepeats ? "workload/rep" : "workload";
        String header = String.format(
                Locale.ROOT,
                "%-14s %12s %12s %10s %10s %10s %10s %10s %10s %8s %10s",
                labelHeader,
                "ops",
                "ops/sec",
                "mean",
                "p50",
                "p90",
                "p99",
                "p99.9",
                "max",
                "errors",
                "bytes/op");
        out.println(header);
        out.println("-".repeat(header.length()));

        for (RunResult r : results) {
            Stats s = r.stats;
            String label = anyRepeats ? (r.workload + "/" + r.repeat) : r.workload;
            String row = String.format(
                    Locale.ROOT,
                    "%-14s %12d %12.1f %10s %10s %10s %10s %10s %10s %8d %10s",
                    label,
                    s.totalOps,
                    s.throughputPerSec,
                    micros(s.meanMicros),
                    micros(s.p50Micros),
                    micros(s.p90Micros),
                    micros(s.p99Micros),
                    micros(s.p999Micros),
                    micros(s.maxMicros),
                    s.errors,
                    bytesPerOp(s.bytesPerOp));
            // Flag rows that had failures so they can't be mistaken for clean runs.
            out.println(s.errors > 0 ? row + "  !" : row);
        }
        out.println();
        out.println("(latencies in microseconds; bytes/op = heap allocated per op; ! = errors)");

        if (anyRepeats) {
            out.println();
            out.println("summary (median throughput across repeats):");
            for (Map.Entry<String, List<RunResult>> e : byWorkload.entrySet()) {
                List<RunResult> runs = e.getValue();
                if (runs.size() < 2) {
                    continue;
                }
                double[] tputs = runs.stream()
                        .mapToDouble(r -> r.stats.throughputPerSec)
                        .sorted()
                        .toArray();
                double median = median(tputs);
                double min = tputs[0];
                double max = tputs[tputs.length - 1];
                double spreadPct = median > 0 ? (max - min) / median * 100.0 : 0.0;
                out.printf(
                        Locale.ROOT,
                        "  %-14s median %,.1f ops/sec, range %,.1f-%,.1f, spread %.1f%%%s%n",
                        e.getKey(),
                        median,
                        min,
                        max,
                        spreadPct,
                        spreadPct > 5.0 ? "  (noisy: >5%)" : "");
            }
        }

        // Repeat any error counts loudly on stderr so a scripted run notices even
        // when stdout is redirected to a results file.
        for (RunResult r : results) {
            if (r.stats.errors > 0) {
                System.err.println(
                        "WARNING: " + r.stats.errors + " errors in " + r.workload + " (repeat " + r.repeat + ")");
            }
        }
    }

    /** Median of a pre-sorted array. */
    private static double median(double[] sorted) {
        int n = sorted.length;
        if (n == 0) {
            return 0.0;
        }
        if (n % 2 == 1) {
            return sorted[n / 2];
        }
        return (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0;
    }

    private static String micros(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String bytesPerOp(double v) {
        return v == Allocation.UNSUPPORTED ? "n/a" : String.format(Locale.ROOT, "%.0f", v);
    }
}
