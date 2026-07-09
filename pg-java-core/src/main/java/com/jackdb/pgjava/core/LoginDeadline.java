package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.transport.Transport;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private final ScheduledFuture<?> future;
    private volatile Transport transport;

    private LoginDeadline(Thread worker, Duration timeout) {
        this.worker = worker;
        this.future = QueryTimers.schedule(this::trip, timeout);
    }

    /** Starts a deadline for {@code timeout}, or returns {@code null} when no timeout applies. */
    static LoginDeadline start(Duration timeout) {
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
        expired.set(true);
        Transport current = transport;
        if (current != null) {
            current.close();
        }
        worker.interrupt();
    }

    /**
     * Cancels the timer and reports whether it had already fired. When it had, the interrupt the
     * timer raised is cleared first so the flag does not leak onto the caller's thread. Returns
     * {@code true} exactly when the deadline expired; the caller then maps the handshake failure
     * to a {@link PgTimeoutException}. Call once from the connecting thread.
     */
    boolean finish() {
        if (!future.cancel(false)) {
            // The task already started; wait for it to finish raising the interrupt before clearing.
            try {
                future.get();
            } catch (Exception ignored) {
                // a one-shot task: any completion (including an exception) means trip() has returned
            }
        }
        boolean tripped = expired.get();
        if (tripped) {
            Thread.interrupted();
        }
        return tripped;
    }
}
