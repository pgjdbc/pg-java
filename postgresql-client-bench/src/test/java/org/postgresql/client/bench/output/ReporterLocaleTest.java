package org.postgresql.client.bench.output;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.postgresql.client.bench.core.RunResult;
import org.postgresql.client.bench.metrics.LatencyRecorder;
import org.postgresql.client.bench.metrics.Stats;

/**
 * Guards against locale-dependent number formatting (e.g. a comma decimal
 * separator under {@code de_DE}) leaking into machine-readable output, and
 * against unescaped control characters in JSON strings.
 *
 * <p>Marked {@link Isolated} because it swaps the JVM-global default {@link Locale}
 * (and restores it), which would corrupt other tests running concurrently.
 */
@Isolated
class ReporterLocaleTest {

    /**
     * A result with fractional metrics so decimal formatting is exercised. Built
     * through the real {@link Stats#from} factory since {@code Stats} is immutable
     * with a private constructor; recording varied latencies yields non-integer
     * percentiles/mean, and a fractional elapsed time yields a fractional rate.
     */
    private static RunResult sampleResult() {
        LatencyRecorder rec = new LatencyRecorder();
        for (int i = 1; i <= 1000; i++) {
            rec.record(i * 1234L, 1); // spread of latencies -> fractional stats
        }
        rec.recordAllocatedBytes(82_937L);
        Stats s = Stats.from(List.of(rec), 2_500_000_000L); // 2.5s -> fractional throughput
        return new RunResult("select-1", s);
    }

    @Test
    void jsonNumbersUseNoLocaleDecimalSeparator() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            new JsonReporter(new PrintStream(buf, true, StandardCharsets.UTF_8))
                    .report(Map.of(), List.of(sampleResult()));
            String out = buf.toString(StandardCharsets.UTF_8);
            // Every numeric value must use '.' as the decimal separator; a German
            // locale would otherwise emit e.g. 4938,2716 which is invalid JSON.
            assertNumericTokensClean(out);
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    void csvNumericCellsHaveNoCommas() {
        Locale saved = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            new CsvReporter(new PrintStream(buf, true, StandardCharsets.UTF_8))
                    .report(Map.of(), List.of(sampleResult()));
            String out = buf.toString(StandardCharsets.UTF_8);
            // The data row must have exactly the header's column count; an extra
            // comma from a locale decimal separator would add columns.
            String[] lines = out.strip().split("\n");
            String header = lines[0];
            String dataRow = lines[lines.length - 1];
            int headerCols = header.split(",", -1).length;
            int dataCols = dataRow.split(",", -1).length;
            assertTrue(
                    headerCols == dataCols,
                    "data row column count (" + dataCols + ") != header (" + headerCols
                            + "); a locale comma likely leaked. row=" + dataRow);
        } finally {
            Locale.setDefault(saved);
        }
    }

    @Test
    void jsonEscapesControlCharacters() {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        // A control char (a bell, code 7) plus a tab in an environment value must both be escaped so
        // the output stays valid JSON. The bell is built from its code point, keeping this source
        // file ASCII; the real control char only exists in the runtime string.
        String control = "ab\t" + ((char) 7) + "cd";
        new JsonReporter(new PrintStream(buf, true, StandardCharsets.UTF_8)).report(Map.of("note", control), List.of());
        String out = buf.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("\\t"), "tab not escaped: " + out);
        assertTrue(out.contains("\\u0007"), "bell char not escaped as \\u0007: " + out);
        assertFalse(out.contains(((char) 7) + ""), "raw control char leaked into JSON: " + out);
    }

    /**
     * Assert that every JSON value token that looks numeric contains only the
     * characters valid in a JSON number. A single trailing structural comma is
     * stripped first; any comma surviving inside the value (a locale separator)
     * then fails the per-character check.
     */
    private static void assertNumericTokensClean(String json) {
        for (String line : json.split("\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String value = line.substring(colon + 1).strip();
            // Drop one trailing structural comma from the object member, if present.
            if (value.endsWith(",")) {
                value = value.substring(0, value.length() - 1).strip();
            }
            if (value.isEmpty()
                    || value.startsWith("\"")
                    || value.startsWith("{")
                    || value.startsWith("[")
                    || value.equals("null")) {
                continue; // strings / structure / nulls are not numeric tokens
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                boolean ok = (c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-';
                assertTrue(ok, "unexpected char '" + c + "' in numeric token: " + line);
            }
        }
    }
}
