package org.postgresql.client.core;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * A shared, daemon-threaded scheduler for client-side timeouts: the out-of-band query cancel
 * (Phase 14) and the connection-handshake login deadline ({@link LoginDeadline}). The single
 * scheduler thread only keeps time: brief, non-blocking expiries ({@link #schedule}) run on it
 * directly, while expiries that block on I/O ({@link #scheduleBlocking}) are handed off to a
 * fresh virtual thread. Without the hand-off one slow expiry would delay every timer in the JVM:
 * the out-of-band cancel opens a side connection (TCP connect, possibly a TLS handshake), and an
 * unresponsive server -- exactly when query timeouts fire, and in bursts -- can block each such
 * cancel for its full cancel/connect timeout. Neither path holds a connection lock, so no virtual
 * thread is pinned (ADR-0001).
 */
final class QueryTimers {

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "pg-java-timeout");
        thread.setDaemon(true);
        return thread;
    });

    private QueryTimers() {}

    /** Schedules a brief, non-blocking expiry; it runs on the scheduler thread itself. */
    static ScheduledFuture<?> schedule(Runnable task, Duration delay) {
        return SCHEDULER.schedule(task, Math.max(1, delay.toMillis()), TimeUnit.MILLISECONDS);
    }

    /**
     * Schedules an expiry that may block on I/O (the out-of-band query cancel): on firing, the
     * scheduler thread only dispatches the task onto a fresh virtual thread. Cancelling the
     * returned future before expiry prevents the dispatch; a disarm that races the firing may
     * still run the task, which is harmless for the query cancel (a cancel racing a completed
     * query is a documented no-op). The task must handle its own failures: an exception on the
     * dispatched thread reaches only the default uncaught-exception handler.
     */
    static ScheduledFuture<?> scheduleBlocking(Runnable task, Duration delay) {
        return schedule(() -> Thread.ofVirtual().name("pg-java-cancel").start(task), delay);
    }
}
