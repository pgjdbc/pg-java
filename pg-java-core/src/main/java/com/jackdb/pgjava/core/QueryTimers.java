package com.jackdb.pgjava.core;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * A shared, daemon-threaded scheduler for client-side timeouts: the out-of-band query cancel
 * (Phase 14) and the connection-handshake login deadline ({@link LoginDeadline}). Each timeout
 * fires a brief, non-blocking action, so a single scheduler thread suffices; it never holds a
 * connection lock, so it does not pin a virtual thread (ADR-0001).
 */
final class QueryTimers {

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "pg-java-timeout");
        thread.setDaemon(true);
        return thread;
    });

    private QueryTimers() {}

    static ScheduledFuture<?> schedule(Runnable task, Duration delay) {
        return SCHEDULER.schedule(task, Math.max(1, delay.toMillis()), TimeUnit.MILLISECONDS);
    }
}
