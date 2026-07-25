package org.postgresql.client.bench.core;

import java.sql.Connection;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import org.postgresql.client.bench.metrics.Allocation;
import org.postgresql.client.bench.metrics.LatencyRecorder;
import org.postgresql.client.bench.workload.Workload;

/**
 * The per-thread hot loop. Drives a {@link Workload} until a stop condition is
 * met, recording each unit's latency into a thread-local {@link LatencyRecorder}.
 *
 * <p>Nothing here allocates or locks on the steady-state path: the connection
 * and any prepared statements are established once in {@link #prepare}, and the
 * recorder is private to this worker.
 */
public final class WorkerLoop implements Runnable {

    private final int workerId;
    private final Workload workload;
    private final BenchmarkContext ctx;
    private final LatencyRecorder recorder = new LatencyRecorder();
    private final ThreadState state;

    /** Stop predicate, evaluated between units. Supplied by the runner per phase. */
    private final Supplier<Boolean> keepRunning;

    private final java.util.concurrent.CountDownLatch readyLatch;
    private final java.util.concurrent.CountDownLatch startLatch;

    private Connection connection;

    public WorkerLoop(
            int workerId,
            Workload workload,
            BenchmarkContext ctx,
            Supplier<Boolean> keepRunning,
            java.util.concurrent.CountDownLatch readyLatch,
            java.util.concurrent.CountDownLatch startLatch) {
        this.workerId = workerId;
        this.workload = workload;
        this.ctx = ctx;
        this.keepRunning = keepRunning;
        this.readyLatch = readyLatch;
        this.startLatch = startLatch;
        this.state = new ThreadState(workerId, ctx.seed);
    }

    /** Open the connection (unless the workload manages its own) and run setup. */
    private void prepare() throws Exception {
        if (!workload.managesOwnConnection()) {
            connection = ctx.connectionFactory.open();
        }
        // setup runs in both cases; connection is null for self-managed workloads.
        workload.setup(connection, ctx);
    }

    @Override
    public void run() {
        try {
            prepare();
        } catch (Exception e) {
            // Could not even prepare: signal ready (so the runner does not hang)
            // and bail. The error count stays zero; absence of ops flags trouble.
            // setup() may have thrown after the connection was already opened, so
            // clean up to avoid leaking it.
            cleanup();
            readyLatch.countDown();
            System.err.println("worker " + workerId + " [" + workload.name() + "] setup failed: "
                    + e.getClass().getName() + ": " + e.getMessage());
            return;
        }

        readyLatch.countDown();
        try {
            startLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cleanup();
            return;
        }

        // Per-worker inter-arrival interval for open-loop (rate-limited) mode.
        // 0 means closed-loop: fire the next op as soon as the last returns.
        long intervalNanos = 0;
        if (ctx.ratePerSec > 0) {
            double perWorker = ctx.ratePerSec / Math.max(ctx.threads, 1);
            intervalNanos = (long) (1_000_000_000.0 / perWorker);
        }

        // Baseline allocation just before the hot path so setup/prepare churn is
        // excluded; the delta at the end is this worker's steady-state garbage.
        long allocStart = Allocation.currentThreadBytes();

        // Abort a hopeless workload rather than spinning at nanosecond pace: if the
        // first ABORT_AFTER units all fail (no success ever), the workload can't run
        // in this environment, so stop early instead of burning CPU for the full run.
        final long abortAfter = 1000;
        long consecutiveFailures = 0;
        long successes = 0;
        boolean firstErrorPrinted = false;

        long base = System.nanoTime();
        long n = 0;
        while (keepRunning.get()) {
            // Open-loop pacing: park until this op's scheduled arrival time. We
            // measure pure service time (after the park) and let the recorder
            // apply coordinated-omission correction against the interval, so our
            // own scheduler jitter is never counted as latency.
            if (intervalNanos > 0) {
                long wait = (base + n * intervalNanos) - System.nanoTime();
                if (wait > 0) {
                    LockSupport.parkNanos(wait);
                }
            }
            long start = System.nanoTime();
            try {
                int ops = workload.runOnce(connection, state);
                long elapsed = System.nanoTime() - start;
                recorder.record(elapsed, ops, intervalNanos);
                successes++;
                consecutiveFailures = 0;
            } catch (Exception e) {
                recorder.recordError();
                consecutiveFailures++;
                if (!firstErrorPrinted) {
                    // Surface the first failure per worker so a run that would
                    // otherwise "succeed" with 0 ops is not silently invisible.
                    firstErrorPrinted = true;
                    System.err.println("worker " + workerId + " [" + workload.name() + "] error: "
                            + e.getClass().getName() + ": " + e.getMessage());
                }
                if (successes == 0 && consecutiveFailures >= abortAfter) {
                    System.err.println("worker " + workerId + " aborting: first " + abortAfter + " ops all failed");
                    break;
                }
            }
            n++;
        }

        if (allocStart != Allocation.UNSUPPORTED) {
            recorder.recordAllocatedBytes(Allocation.currentThreadBytes() - allocStart);
        }

        cleanup();
    }

    private void cleanup() {
        if (connection != null) {
            try {
                workload.teardown(connection);
            } catch (RuntimeException ignored) {
                // teardown must not abort cleanup
            }
            try {
                connection.close();
            } catch (Exception ignored) {
                // best effort
            }
        }
    }

    public LatencyRecorder recorder() {
        return recorder;
    }
}
