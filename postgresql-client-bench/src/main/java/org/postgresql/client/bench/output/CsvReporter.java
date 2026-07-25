package org.postgresql.client.bench.output;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.postgresql.client.bench.core.RunResult;
import org.postgresql.client.bench.metrics.Allocation;
import org.postgresql.client.bench.metrics.Stats;

/**
 * Emits one CSV row per workload with a fixed header. The environment metadata
 * is written as leading comment lines (prefixed with {@code #}) so the file is
 * still self-describing without breaking column parsing.
 */
public final class CsvReporter implements Reporter {

    // New columns are appended at the end so existing column positions
    // (ops_per_sec = 5, p99_us = 9) stay stable for downstream scripts.
    private static final String HEADER = "workload,total_ops,errors,elapsed_seconds,ops_per_sec,"
            + "mean_us,p50_us,p90_us,p99_us,p999_us,max_us,bytes_per_op,repeat";

    private final PrintStream out;

    public CsvReporter(PrintStream out) {
        this.out = out;
    }

    @Override
    public void report(Map<String, String> environment, List<RunResult> results) {
        for (Map.Entry<String, String> e : environment.entrySet()) {
            out.println("# " + e.getKey() + "=" + e.getValue());
        }
        out.println(HEADER);
        for (RunResult r : results) {
            Stats s = r.stats;
            out.printf(
                    Locale.ROOT,
                    "%s,%d,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%s,%d%n",
                    r.workload,
                    s.totalOps,
                    s.errors,
                    s.elapsedSeconds,
                    s.throughputPerSec,
                    s.meanMicros,
                    s.p50Micros,
                    s.p90Micros,
                    s.p99Micros,
                    s.p999Micros,
                    s.maxMicros,
                    bytesPerOp(s.bytesPerOp),
                    r.repeat);
        }
    }

    /** Empty cell (not a number) when allocation accounting is unavailable. */
    private static String bytesPerOp(double v) {
        return v == Allocation.UNSUPPORTED ? "" : String.format(Locale.ROOT, "%.4f", v);
    }
}
