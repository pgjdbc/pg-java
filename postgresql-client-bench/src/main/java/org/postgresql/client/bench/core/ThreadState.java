package org.postgresql.client.bench.core;

import java.util.Random;

/**
 * Mutable per-worker state passed into each {@code runOnce} call. Holds a
 * deterministic RNG (seeded per worker) and the worker's index so workloads can
 * generate reproducible, non-overlapping data without sharing state.
 */
public final class ThreadState {

    public final int workerId;
    public final Random random;

    public ThreadState(int workerId, long seed) {
        this.workerId = workerId;
        // Offset the seed by the worker id so each worker has its own stream.
        this.random = new Random(seed + workerId);
    }
}
