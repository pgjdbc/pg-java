package org.postgresql.client.bench.jmh;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/**
 * Proves the JMH harness is wired: the annotation processor generated the {@code BenchmarkList}
 * and a benchmark actually executes. Runs one decode benchmark in-process (forks=0) with a single
 * tiny warmup/measurement iteration -- enough to exercise the generated harness without turning a
 * unit-test run into a benchmark. A missing generator or a broken {@code @Benchmark} body fails
 * here rather than only when someone runs the jar.
 */
class BenchmarkWiringTest {

    @Test
    void oneBenchmarkRunsThroughTheGeneratedHarness() throws Exception {
        Collection<RunResult> results = new Runner(new OptionsBuilder()
                        .include(ScalarDecodeBenchmark.class.getName() + "\\.int4Binary")
                        .forks(0)
                        .warmupIterations(1)
                        .warmupTime(TimeValue.milliseconds(50))
                        .measurementIterations(1)
                        .measurementTime(TimeValue.milliseconds(50))
                        .shouldFailOnError(true)
                        .build())
                .run();

        assertFalse(results.isEmpty(), "the benchmark did not run -- is the JMH generator wired?");
        double nsPerOp = results.iterator().next().getPrimaryResult().getScore();
        assertTrue(nsPerOp > 0 && Double.isFinite(nsPerOp), "implausible score: " + nsPerOp);
    }
}
