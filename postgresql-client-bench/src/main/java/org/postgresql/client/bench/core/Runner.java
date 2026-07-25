package org.postgresql.client.bench.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.postgresql.client.bench.metrics.LatencyRecorder;
import org.postgresql.client.bench.metrics.Stats;
import org.postgresql.client.bench.workload.Workload;

/**
 * Orchestrates a workload run: a discarded warmup phase (to let the JIT compile
 * the hot path) followed by the measured phase whose statistics are returned.
 *
 * <p>Each phase spins up one {@link WorkerLoop} per worker, waits for every
 * worker to open its connection and finish setup, then releases them together
 * via a start latch so measurement begins from a synchronized point.
 *
 * <p>Workers run on platform threads by default, or on virtual threads when
 * {@code ctx.virtualThreads} is set -- the latter is the high-concurrency scenario
 * that showcases pg-java's non-pinning behavior (N5.1).
 */
public final class Runner {

    private final BenchmarkContext ctx;

    public Runner(BenchmarkContext ctx) {
        this.ctx = ctx;
    }

    /**
     * Run warmup (if configured) then {@code ctx.repeat} back-to-back measured
     * phases for one workload, returning one result per phase (repeat 1..N).
     *
     * <p>{@code beforePhase} runs on this thread, with no workers active, before
     * warmup and before every measured phase. Write workloads use it to truncate
     * the write table so each repeat measures steady-state throughput instead of a
     * decay curve as the table bloats across back-to-back repeats; read-only
     * workloads pass a no-op.
     *
     * @param workloadFactory supplies a fresh per-worker workload instance
     * @param beforePhase per-phase reset hook (never null; use {@code () -> {}} for none)
     */
    public List<RunResult> run(String name, Supplier<Workload> workloadFactory, Runnable beforePhase)
            throws InterruptedException {
        if (ctx.warmupNanos > 0) {
            beforePhase.run();
            phase(workloadFactory, true, 0);
        }
        int repeats = Math.max(ctx.repeat, 1);
        List<RunResult> out = new ArrayList<>(repeats);
        for (int i = 1; i <= repeats; i++) {
            beforePhase.run();
            out.add(phase(workloadFactory, false, i));
        }
        return out;
    }

    private RunResult phase(Supplier<Workload> workloadFactory, boolean warmup, int repeat)
            throws InterruptedException {
        int workers = ctx.threads;
        CountDownLatch readyLatch = new CountDownLatch(workers);
        CountDownLatch startLatch = new CountDownLatch(1);

        AtomicBoolean running = new AtomicBoolean(true);
        Supplier<Boolean> keepRunning;
        if (ctx.durationBased) {
            keepRunning = running::get;
        } else {
            // Count-based: a shared counter caps total iterations. This adds one
            // atomic per iteration (mild contention); duration-based is the
            // contention-free default.
            AtomicLong remaining = new AtomicLong(warmup ? Long.MAX_VALUE : ctx.count);
            keepRunning = () -> running.get() && remaining.getAndDecrement() > 0;
        }

        List<WorkerLoop> loops = new ArrayList<>(workers);
        List<Thread> threads = new ArrayList<>(workers);
        for (int i = 0; i < workers; i++) {
            WorkerLoop loop = new WorkerLoop(i, workloadFactory.get(), ctx, keepRunning, readyLatch, startLatch);
            loops.add(loop);
            Thread t = newWorkerThread(loop, i);
            threads.add(t);
            t.start();
        }

        // Wait until every worker has connected and completed setup.
        readyLatch.await();

        long start = System.nanoTime();
        startLatch.countDown();

        // Warmup is always time-bounded by warmupNanos (its iteration counter is
        // left uncapped in count mode), as is the measured phase in duration
        // mode. A count-based measured phase ends when the counter is exhausted,
        // so it isn't timed here -- we just join.
        if (warmup || ctx.durationBased) {
            awaitDurationOrAllDone(threads, warmup ? ctx.warmupNanos : ctx.durationNanos);
            running.set(false);
        }

        for (Thread t : threads) {
            t.join();
        }
        long elapsed = System.nanoTime() - start;

        List<LatencyRecorder> recorders = new ArrayList<>(workers);
        for (WorkerLoop loop : loops) {
            recorders.add(loop.recorder());
        }
        return new RunResult(workloadFactory.get().name(), Stats.from(recorders, elapsed), repeat);
    }

    /** Create a worker thread, virtual or platform per the run configuration. */
    private Thread newWorkerThread(Runnable loop, int index) {
        String name = "bench-worker-" + index;
        return ctx.virtualThreads
                ? Thread.ofVirtual().name(name).unstarted(loop)
                : Thread.ofPlatform().name(name).unstarted(loop);
    }

    /**
     * Sleep for {@code nanos}, but return early if every worker has already
     * exited (e.g. they all aborted after a hopeless workload). Polls in short
     * slices so a dead fleet is noticed promptly without busy-waiting; a healthy
     * run stays alive the whole time and so sleeps the full duration as before.
     */
    private static void awaitDurationOrAllDone(List<Thread> threads, long nanos) throws InterruptedException {
        long deadline = System.nanoTime() + nanos;
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            boolean anyAlive = false;
            for (Thread t : threads) {
                if (t.isAlive()) {
                    anyAlive = true;
                    break;
                }
            }
            if (!anyAlive) {
                return;
            }
            long slice = Math.min(remaining, 50_000_000L); // 50ms cap
            Thread.sleep(slice / 1_000_000L, (int) (slice % 1_000_000L));
        }
    }
}
