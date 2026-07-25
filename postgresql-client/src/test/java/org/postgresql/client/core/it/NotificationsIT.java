package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgNotification;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises LISTEN/NOTIFY end-to-end against a real PostgreSQL: a notifier session raises
 * NOTIFY and a listening session collects the resulting {@link PgNotification}s. This covers
 * the asynchronous-message / event model where the server delivers NotificationResponse
 * messages either piggybacked on other traffic or at transaction boundaries, so an idle
 * listener must perform a round trip (here via {@link CoreConnection#pollNotifications()}) to
 * pick them up (ADR-0003).
 *
 * <p>Delivery timing is not deterministic, so each assertion uses a bounded retry loop around
 * pollNotifications() rather than a single call.
 */
@Timeout(60)
class NotificationsIT extends AbstractPostgresIT {

    /** Upper bound on poll attempts before a test gives up waiting for a notification. */
    private static final int MAX_POLL_ATTEMPTS = 20;

    /** Pause between poll attempts, giving the server time to flush pending notifications. */
    private static final long POLL_SLEEP_MILLIS = 50L;

    /** Runs {@code sql} purely for its side effect, discarding (and closing) the result stream. */
    private static void run(CoreConnection connection, String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            // LISTEN/NOTIFY produce no rows; we only need the command to complete.
            while (rs.next()) {
                // drain
            }
        }
    }

    /**
     * Polls {@code listener} until at least one notification arrives or attempts are exhausted,
     * returning the first batch seen (possibly empty if nothing was delivered).
     */
    private static List<PgNotification> pollForAny(CoreConnection listener) throws InterruptedException {
        for (int attempt = 0; attempt < MAX_POLL_ATTEMPTS; attempt++) {
            List<PgNotification> batch = listener.pollNotifications();
            if (!batch.isEmpty()) {
                return batch;
            }
            Thread.sleep(POLL_SLEEP_MILLIS);
        }
        return List.of();
    }

    /**
     * Polls {@code listener} repeatedly, accumulating notifications until {@code expected} have
     * been collected or attempts are exhausted.
     */
    private static List<PgNotification> pollForCount(CoreConnection listener, int expected)
            throws InterruptedException {
        List<PgNotification> collected = new ArrayList<>();
        for (int attempt = 0; attempt < MAX_POLL_ATTEMPTS && collected.size() < expected; attempt++) {
            collected.addAll(listener.pollNotifications());
            if (collected.size() >= expected) {
                break;
            }
            Thread.sleep(POLL_SLEEP_MILLIS);
        }
        return collected;
    }

    @Test
    void receivesNotificationFromAnotherConnection() throws InterruptedException {
        try (CoreConnection listener = PgConnections.connect(connectionConfig().build());
                CoreConnection notifier =
                        PgConnections.connect(connectionConfig().build())) {
            run(listener, "LISTEN chan1");
            run(notifier, "NOTIFY chan1, 'hello'");

            List<PgNotification> received = pollForAny(listener);
            assertFalse(received.isEmpty(), "expected a notification on chan1");
            PgNotification n = received.get(0);
            assertEquals("chan1", n.channel());
            assertEquals("hello", n.payload());
        }
    }

    @Test
    void selfNotificationIsReceived() throws InterruptedException {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            run(connection, "LISTEN selfchan");
            run(connection, "NOTIFY selfchan, 'self'");

            List<PgNotification> received = pollForAny(connection);
            assertFalse(received.isEmpty(), "expected a self-notification on selfchan");
            PgNotification n = received.get(0);
            assertEquals("selfchan", n.channel());
            assertEquals("self", n.payload());
            // A self-notify is tagged with this very backend's process id.
            assertEquals(connection.backendKeyData().processId(), n.processId());
        }
    }

    @Test
    void notificationCarriesEmptyPayloadWhenNoneGiven() throws InterruptedException {
        try (CoreConnection listener = PgConnections.connect(connectionConfig().build());
                CoreConnection notifier =
                        PgConnections.connect(connectionConfig().build())) {
            run(listener, "LISTEN chan2");
            run(notifier, "NOTIFY chan2");

            List<PgNotification> received = pollForAny(listener);
            assertFalse(received.isEmpty(), "expected a notification on chan2");
            PgNotification n = received.get(0);
            assertEquals("chan2", n.channel());
            assertEquals("", n.payload());
        }
    }

    @Test
    void backgroundListenerDeliversNotification() throws Exception {
        // analysis-004 F10: the background listener owns the socket; delivery is push-based.
        try (CoreConnection listener = PgConnections.connect(connectionConfig().build());
                CoreConnection notifier =
                        PgConnections.connect(connectionConfig().build())) {
            run(listener, "LISTEN bgchan");
            AtomicReference<PgNotification> received = new AtomicReference<>();
            CountDownLatch latch = new CountDownLatch(1);
            listener.startNotificationListener(n -> {
                received.set(n);
                latch.countDown();
            });

            // While listening, queries on the listener connection are rejected, not corrupted.
            PgException error = assertThrows(PgException.class, () -> listener.execute("SELECT 1"));
            assertTrue(error.getMessage().contains("notification listener"), error.getMessage());

            run(notifier, "NOTIFY bgchan, 'bg'");
            assertTrue(latch.await(10, TimeUnit.SECONDS), "background listener did not deliver the notification");
            assertEquals("bgchan", received.get().channel());
            assertEquals("bg", received.get().payload());

            // stopListening returns the connection to query duty; polling works again.
            listener.stopListening();
            run(listener, "SELECT 1");
            assertTrue(listener.isOpen());
        }
    }

    @Test
    void multipleNotificationsAreQueued() throws InterruptedException {
        try (CoreConnection listener = PgConnections.connect(connectionConfig().build());
                CoreConnection notifier =
                        PgConnections.connect(connectionConfig().build())) {
            run(listener, "LISTEN chan3");
            run(notifier, "NOTIFY chan3, 'one'");
            run(notifier, "NOTIFY chan3, 'two'");
            run(notifier, "NOTIFY chan3, 'three'");

            List<PgNotification> received = pollForCount(listener, 3);
            assertEquals(3, received.size(), "expected all three notifications");
            List<String> payloads = new ArrayList<>();
            for (PgNotification n : received) {
                assertEquals("chan3", n.channel());
                payloads.add(n.payload());
            }
            assertTrue(payloads.contains("one"), "missing payload 'one'");
            assertTrue(payloads.contains("two"), "missing payload 'two'");
            assertTrue(payloads.contains("three"), "missing payload 'three'");
        }
    }
}
