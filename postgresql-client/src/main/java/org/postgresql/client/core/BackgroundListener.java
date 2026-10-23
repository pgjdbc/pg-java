package org.postgresql.client.core;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.LogText;
import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.NoticeResponse;
import org.postgresql.client.protocol.message.NotificationResponse;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The dedicated background LISTEN/NOTIFY reader for one connection (Phase 18): a virtual thread
 * that reads async messages and hands notifications to the installed handler until stopped. While
 * it runs the connection rejects queries (analysis-004 F10) instead of corrupting the shared wire
 * with concurrent reads.
 */
final class BackgroundListener {

    private static final Logger LOG = LoggerFactory.getLogger(BackgroundListener.class);

    /** Poll tick for the background listener: bounds stop() latency (Phase 18, F10). */
    private static final Duration LISTEN_POLL_TICK = Duration.ofMillis(250);

    private final CoreConnection connection;

    private volatile boolean listening;
    private volatile boolean stopRequested;
    private @Nullable Thread thread;

    BackgroundListener(CoreConnection connection) {
        this.connection = connection;
    }

    /** Whether the reader thread currently owns the wire (queries must be rejected). */
    boolean listening() {
        return listening;
    }

    /**
     * Starts the reader thread. The caller has already validated the connection is open and idle
     * and installed the notification handler. Do NOT interrupt the returned thread -- interrupting
     * a virtual thread blocked on socket I/O closes the socket. Reads tick on a short read timeout
     * so {@link #stop()} takes effect without closing the socket.
     */
    Thread start() {
        stopRequested = false;
        listening = true;
        connection.channelForExecutor().transport().setReadTimeout(LISTEN_POLL_TICK);
        Thread reader = Thread.ofVirtual().name("pg-java-listen").unstarted(this::loop);
        thread = reader;
        reader.start();
        return reader;
    }

    /**
     * Stops the reader and blocks until it exits (bounded by the listen poll tick); a no-op when
     * none is running.
     */
    void stop() {
        Thread reader = thread;
        if (reader == null) {
            return;
        }
        stopRequested = true;
        try {
            reader.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PgException("interrupted while stopping the notification listener", e);
        }
        thread = null;
    }

    /**
     * Reader loop: routes async messages to their handlers; a read-timeout tick (nothing consumed,
     * the decoder buffers partial frames) just re-checks the stop flag. Any non-async message means
     * the protocol stream is desynchronized -- no query is in flight while listening -- so the
     * connection is marked broken and surfaced via WARN instead of being silently discarded
     * (analysis-004 F10).
     */
    private void loop() {
        try {
            while (connection.isOpen() && !stopRequested) {
                BackendMessage message;
                try {
                    message = connection.channelForExecutor().next();
                } catch (PgTimeoutException tick) {
                    continue; // idle poll tick: re-check the stop flag and read again
                }
                switch (message) {
                    case NoticeResponse notice -> connection.onNotice(ServerErrors.toNotice(notice.fields()));
                    case ParameterStatus status -> connection.applyParameterStatus(status.name(), status.value());
                    case NotificationResponse n ->
                        connection.onNotification(new PgNotification(n.processId(), n.channel(), n.payload()));
                    case ErrorResponse error -> {
                        // Unsolicited errors are terminal (e.g. FATAL 57P01 admin shutdown).
                        LOG.warn(
                                "notification listener received server error: {}",
                                LogText.escape(ServerErrors.toServerMessage(error.fields())
                                        .message()));
                        connection.markBroken();
                        return;
                    }
                    default -> {
                        LOG.warn(
                                "notification listener received unexpected {}; marking connection broken",
                                message.getClass().getSimpleName());
                        connection.markBroken();
                        return;
                    }
                }
            }
        } catch (RuntimeException e) {
            // The socket closed or the read failed while blocked. Log it unless the connection
            // is already closing (a stopped listener's socket teardown is not news): an
            // unexplained silently-broken connection is the worst diagnostic (F2).
            if (connection.isOpen() && !stopRequested) {
                LOG.warn("notification listener failed; marking the connection broken", e);
            }
            connection.markBroken();
        } finally {
            connection.clearNotificationHandler();
            listening = false;
            if (connection.isOpen()) {
                connection.restoreConfiguredReadTimeout();
            }
        }
    }
}
