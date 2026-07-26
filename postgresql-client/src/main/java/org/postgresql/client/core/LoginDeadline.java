package org.postgresql.client.core;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.transport.Transport;

/**
 * A wall-clock deadline for the whole connection handshake -- TCP/TLS negotiation, the startup
 * exchange, and authentication -- enforcing {@code loginTimeout}. Unlike the per-read socket
 * timeout, this bounds the entire login even when each individual read returns promptly: for
 * example a slow server-side SCRAM iteration count that dribbles auth responses just under the
 * socket timeout would never trip {@code socketTimeout} but does trip this deadline.
 *
 * <p>On expiry it closes the in-progress transport (which unblocks a blocking socket read or a
 * TLS handshake) and interrupts the connecting thread (which unblocks an interruptible channel
 * read on a Unix-domain socket). The connecting thread observes the resulting failure and, seeing
 * {@link #finish()} report expiry, reports a {@link PgTimeoutException}. Scheduling uses the shared
 * daemon timer ({@link QueryTimers}); it never holds a lock, so it does not pin a virtual thread
 * (ADR-0001).
 */
final class LoginDeadline {

    private final Thread worker;
    private final AtomicBoolean expired = new AtomicBoolean(false);

    /**
     * Won exactly once, by whichever of {@link #trip()} or {@link #finish()} CASes {@code false ->
     * true} first. The winner owns the outcome: if {@code trip()} wins it raises the interrupt and
     * counts down {@link #done}; if {@code finish()} wins, {@code trip()} becomes a no-op and never
     * touches the worker. This makes the race deterministic in a way the {@link ScheduledFuture}
     * cannot -- a {@code FutureTask} stays {@code NEW} for the whole duration of the callable, so
     * {@code cancel(false)} can return {@code true} while {@code trip()} is mid-flight.
     */
    private final AtomicBoolean disarmed = new AtomicBoolean(false);

    /** Counted down by {@link #trip()} once it has finished raising the interrupt. */
    private final CountDownLatch done = new CountDownLatch(1);

    private final ScheduledFuture<?> future;
    private volatile @Nullable Transport transport;

    private LoginDeadline(Thread worker, Duration timeout) {
        this.worker = worker;
        this.future = QueryTimers.schedule(this::trip, timeout);
    }

    /** Starts a deadline for {@code timeout}, or returns {@code null} when no timeout applies. */
    static @Nullable LoginDeadline start(@Nullable Duration timeout) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return null;
        }
        return new LoginDeadline(Thread.currentThread(), timeout);
    }

    /** Records the transport to abort if the deadline fires; call as each transport is created. */
    void track(Transport transport) {
        this.transport = transport;
    }

    /**
     * Whether the deadline has already fired. The ssl-prefer retry loop must consult this before
     * opening another attempt: the timer is one-shot, so an attempt started after expiry would
     * have no deadline at all and could block indefinitely on a silent server.
     */
    boolean expired() {
        return expired.get();
    }

    private void trip() {
        if (!disarmed.compareAndSet(false, true)) {
            // finish() got here first and took ownership: do nothing, and in particular never
            // interrupt the worker -- it has already moved on.
            return;
        }
        try {
            expired.set(true);
            Transport current = transport;
            if (current != null) {
                current.close();
            }
            worker.interrupt();
        } finally {
            done.countDown();
        }
    }

    /**
     * Cancels the timer and reports whether it had already fired. When it had, the interrupt the
     * timer raised is cleared first so the flag does not leak onto the caller's thread. Returns
     * {@code true} exactly when the deadline expired; the caller then maps the handshake failure
     * to a {@link PgTimeoutException}. Call once from the connecting thread.
     *
     * <p>The trip/finish race is resolved by {@link #disarmed}, not by the {@link ScheduledFuture}:
     * {@code cancel(false)} is only a best-effort attempt to keep a not-yet-started task from
     * dispatching. Whoever CASes {@code disarmed} first owns the outcome. If {@code finish()} wins,
     * {@code trip()} will never run its body, so the deadline did not expire. If {@code trip()} won
     * (it is running now or already ran) we await {@link #done} so the interrupt it raises has
     * definitely landed before we clear it -- otherwise a {@code trip()} preempted just before
     * {@code worker.interrupt()} would post the flag after our clear and leak it to the caller.
     */
    boolean finish() {
        // Best effort: stop a task that has not begun from ever dispatching. If it has begun (or
        // already finished), disarmed decides the outcome below.
        future.cancel(false);
        if (!disarmed.compareAndSet(false, true)) {
            // trip() won the CAS: it is raising (or has raised) the interrupt. Wait for it to finish
            // so we clear a flag that has actually been posted. The wait must be uninterruptible --
            // an interrupt seen here is exactly the one trip() is delivering, so we swallow it and
            // let the final Thread.interrupted() clear it.
            boolean interruptedWhileWaiting = false;
            while (true) {
                try {
                    done.await();
                    break;
                } catch (InterruptedException e) {
                    interruptedWhileWaiting = true;
                }
            }
            boolean tripped = expired.get();
            if (tripped) {
                Thread.interrupted();
            } else if (interruptedWhileWaiting) {
                // Defensive: preserve an interrupt that was not the deadline's doing.
                Thread.currentThread().interrupt();
            }
            return tripped;
        }
        // finish() won the CAS: trip() will never run its body, so the deadline did not expire.
        return expired.get();
    }
}
