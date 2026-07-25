package org.postgresql.client.bench.output;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.postgresql.client.bench.core.RunResult;
import org.postgresql.client.bench.metrics.Allocation;
import org.postgresql.client.bench.metrics.Stats;

/**
 * Emits results as a single JSON object: an {@code environment} map plus a
 * {@code results} array. Hand-rolled to avoid a JSON dependency and keep startup
 * lean.
 */
public final class JsonReporter implements Reporter {

    private final PrintStream out;

    public JsonReporter(PrintStream out) {
        this.out = out;
    }

    @Override
    public void report(Map<String, String> environment, List<RunResult> results) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n");

        sb.append("  \"environment\": {");
        boolean first = true;
        for (Map.Entry<String, String> e : environment.entrySet()) {
            sb.append(first ? "\n" : ",\n");
            first = false;
            sb.append("    ").append(quote(e.getKey())).append(": ").append(quote(e.getValue()));
        }
        sb.append(environment.isEmpty() ? "}" : "\n  }").append(",\n");

        sb.append("  \"results\": [");
        for (int i = 0; i < results.size(); i++) {
            RunResult r = results.get(i);
            Stats s = r.stats;
            sb.append(i == 0 ? "\n" : ",\n");
            sb.append("    {\n");
            sb.append("      ")
                    .append(quote("workload"))
                    .append(": ")
                    .append(quote(r.workload))
                    .append(",\n");
            sb.append(num("repeat", r.repeat)).append(",\n");
            sb.append(num("totalOps", s.totalOps)).append(",\n");
            sb.append(num("errors", s.errors)).append(",\n");
            sb.append(num("elapsedSeconds", s.elapsedSeconds)).append(",\n");
            sb.append(num("throughputPerSec", s.throughputPerSec)).append(",\n");
            sb.append(num("meanMicros", s.meanMicros)).append(",\n");
            sb.append(num("p50Micros", s.p50Micros)).append(",\n");
            sb.append(num("p90Micros", s.p90Micros)).append(",\n");
            sb.append(num("p99Micros", s.p99Micros)).append(",\n");
            sb.append(num("p999Micros", s.p999Micros)).append(",\n");
            sb.append(num("maxMicros", s.maxMicros)).append(",\n");
            sb.append(allocNum("allocatedBytes", s.allocatedBytes)).append(",\n");
            sb.append(allocNum("bytesPerOp", s.bytesPerOp)).append("\n");
            sb.append("    }");
        }
        sb.append(results.isEmpty() ? "]" : "\n  ]").append("\n");

        sb.append("}");
        out.println(sb);
    }

    private static String num(String key, long value) {
        return "      " + quote(key) + ": " + value;
    }

    private static String num(String key, double value) {
        return "      " + quote(key) + ": " + String.format(Locale.ROOT, "%.4f", value);
    }

    /** Emit an allocation figure as a number, or JSON null when unsupported. */
    private static String allocNum(String key, long value) {
        String v = value == Allocation.UNSUPPORTED ? "null" : Long.toString(value);
        return "      " + quote(key) + ": " + v;
    }

    private static String allocNum(String key, double value) {
        String v = value == Allocation.UNSUPPORTED ? "null" : String.format(Locale.ROOT, "%.4f", value);
        return "      " + quote(key) + ": " + v;
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2);
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        // Other control characters must be escaped to stay valid JSON.
                        b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        b.append('"');
        return b.toString();
    }
}
