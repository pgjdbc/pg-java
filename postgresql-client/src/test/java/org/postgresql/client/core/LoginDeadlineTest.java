package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.transport.Transport;

/**
 * Directly exercises the {@link LoginDeadline} trip/finish race. {@code LoginDeadline} is
 * package-private, so this test can construct the exact interleaving that leaked an interrupt out
 * of {@code PgConnections.connect()}: the timer fires and closes the transport, the connecting
 * thread's read unwinds, and it calls {@link LoginDeadline#finish()} while {@code trip()} is still
 * mid-flight (having set {@code expired} and closed the transport but not yet interrupted the
 * worker).
 */
@Timeout(30)
class LoginDeadlineTest {

    /** A no-op transport the deadline can track and close; its I/O is never driven here. */
    private static final class NoOpTransport implements Transport {
        private volatile boolean open = true;

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return -1;
        }

        @Override
        public void write(byte[] data, int offset, int length) {}

        @Override
        public void flush() {}

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public void close() {
            open = false;
        }
    }

    @Test
    void finishNeverLeaksTheInterruptRegardlessOfInterleaving() throws InterruptedException {
        // Sweep the pre-finish delay across the ~1ms timer boundary so that, over many iterations,
        // finish() is called both before the timer fires (finish wins the CAS) and while trip() is
        // mid-flight (trip wins). In every case the worker thread must be left without an interrupt
        // flag, and finish()'s return value must equal whether the deadline actually expired.
        int iterations = 3_000;
        Thread worker = new Thread(() -> {
            for (int i = 0; i < iterations; i++) {
                LoginDeadline deadline = LoginDeadline.start(Duration.ofMillis(1));
                deadline.track(new NoOpTransport());

                // Vary the wait (0 .. ~2ms) so finish() lands on both sides of the 1ms deadline.
                LockSupport.parkNanos((i % 40) * 50_000L);

                boolean tripped = deadline.finish();

                // The interrupt the timer may have raised must never survive finish().
                assertFalse(Thread.currentThread().isInterrupted(), "interrupt leaked past finish() on iteration " + i);
                // The reported outcome must agree with the observable state.
                assertEquals(tripped, deadline.expired(), "finish() return disagreed with expired()");
            }
        });

        // Keep what the worker threw: the assertion below is the only place it can be reported, and
        // "something failed" without the cause makes a stress failure much harder to chase.
        AtomicReference<Throwable> failure = new AtomicReference<>();
        worker.setUncaughtExceptionHandler((t, e) -> failure.set(e));
        worker.start();
        worker.join();
        assertNull(
                failure.get(),
                () -> "the stress worker observed a leaked interrupt or a mismatched outcome: " + failure.get());
    }
}
