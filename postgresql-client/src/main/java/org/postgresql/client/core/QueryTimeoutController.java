package org.postgresql.client.core;

import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The client-side query timeout for one connection (Phase 14, analysis-004 F8, N1.21): arms an
 * out-of-band cancel that fires unless the query's disarm action runs first, and escalates to a
 * socket close when the advisory cancel does not end the query.
 */
final class QueryTimeoutController {

    private static final Logger LOG = LoggerFactory.getLogger(QueryTimeoutController.class);

    /**
     * Grace between the out-of-band cancel attempt and the second-stage socket close (N1.21). It
     * starts after the cancel connect attempt returned, so it only needs to cover the server
     * acting on a delivered CancelRequest; a cancel that never lands (dead network path, wedged
     * server) leaves the caller blocked on the socket read forever without this stage.
     */
    private static final Duration CANCEL_ESCALATION_GRACE = Duration.ofSeconds(5);

    private final CoreConnection connection;

    /** Per-execute query timeout override (JDBC {@code Statement.setQueryTimeout}); null uses the config. */
    @Nullable
    Duration override;

    /** The most recently armed query-timeout future; a package-private seam for unit tests. */
    @Nullable
    ScheduledFuture<?> active;

    QueryTimeoutController(CoreConnection connection) {
        this.connection = connection;
    }

    /**
     * Arms the query timeout: schedules an out-of-band cancel that fires unless the returned
     * disarm action runs first. Called BEFORE sending the request so a query that blocks before
     * its first server flush -- the primary timeout case, e.g. a bare {@code pg_sleep} -- is
     * covered, and so results that complete during priming disarm via the stream's close hook.
     * Returns {@code null} when no timeout applies. The disarm action is idempotent
     * ({@code ScheduledFuture.cancel} is a no-op once fired or cancelled); a 0A000 re-prepare
     * retry arms a fresh, attempt-scoped timer. The server {@code statement_timeout} is a
     * separate, server-side mechanism a caller may set via SET.
     */
    @Nullable
    Runnable arm() {
        Duration timeout = override != null ? override : connection.config().queryTimeout();
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return null;
        }
        // The completing query and the firing timer race on this flag: whoever flips it from true
        // wins. cancel(false) only stops a not-yet-started dispatch, so a task that already started on
        // its virtual thread would still send a CancelRequest -- which, landing after the query
        // finished, would cancel the NEXT innocent query with 57014 (A12-M12). The CAS closes that:
        // if the query disarms first, the started task sees false and skips the cancel.
        AtomicBoolean armed = new AtomicBoolean(true);
        // Cleared by the disarm; the second-stage escalation checks it before closing the socket.
        AtomicBoolean inFlight = new AtomicBoolean(true);
        AtomicReference<ScheduledFuture<?>> escalation = new AtomicReference<>();
        ScheduledFuture<?> future = QueryTimers.scheduleBlocking(
                () -> {
                    if (!armed.compareAndSet(true, false)) {
                        return; // already disarmed by the completing query; do not cancel later work
                    }
                    try {
                        connection.cancel();
                    } catch (RuntimeException ignored) {
                        // a failed cancel is non-fatal; the second stage below still escalates
                    }
                    // Second stage (N1.21): the CancelRequest is advisory. If the query is still
                    // in flight after the grace period, close the socket so the blocked read
                    // fails loudly and the connection reports broken, instead of waiting forever.
                    escalation.set(
                            QueryTimers.scheduleBlocking(() -> escalateStuckCancel(inFlight), CANCEL_ESCALATION_GRACE));
                    // A disarm racing the scheduling above may have missed the reference; it
                    // already cleared inFlight, so the task no-ops -- just stop the timer.
                    ScheduledFuture<?> scheduled = escalation.get();
                    if (!inFlight.get() && scheduled != null) {
                        scheduled.cancel(false);
                    }
                },
                timeout);
        active = future;
        return () -> {
            armed.set(false); // beat a started timer task to the cancel; it sees this and skips
            inFlight.set(false); // the escalation stage checks this before closing the socket
            future.cancel(false);
            ScheduledFuture<?> pending = escalation.get();
            if (pending != null) {
                pending.cancel(false);
            }
        };
    }

    /**
     * The query-timeout second stage (N1.21): called when the out-of-band cancel did not end the
     * query within {@link #CANCEL_ESCALATION_GRACE}. Marks the connection broken and closes the
     * transport so a caller blocked on the socket read fails instead of waiting forever. No-ops
     * when {@code inFlight} was already cleared by the completing query's disarm.
     */
    void escalateStuckCancel(AtomicBoolean inFlight) {
        if (!inFlight.compareAndSet(true, false)) {
            return; // the query completed while the grace period ran
        }
        LOG.warn(
                "query timeout: the out-of-band cancel did not end the query within {};"
                        + " closing the connection (database={}, user={})",
                CANCEL_ESCALATION_GRACE,
                connection.config().database(),
                connection.config().user());
        connection.markBroken();
        try {
            connection.channelForExecutor().transport().close();
        } catch (RuntimeException ignored) {
            // already closing/closed
        }
    }
}
