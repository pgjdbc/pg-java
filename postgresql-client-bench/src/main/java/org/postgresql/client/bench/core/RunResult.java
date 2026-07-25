package org.postgresql.client.bench.core;

import org.postgresql.client.bench.metrics.Stats;

/** Result of one measured workload run: its name plus aggregated statistics. */
public final class RunResult {

    public final String workload;
    public final Stats stats;
    /** 1-based index of this measured phase within a {@code --repeat} run. */
    public final int repeat;

    public RunResult(String workload, Stats stats) {
        this(workload, stats, 1);
    }

    public RunResult(String workload, Stats stats, int repeat) {
        this.workload = workload;
        this.stats = stats;
        this.repeat = repeat;
    }
}
