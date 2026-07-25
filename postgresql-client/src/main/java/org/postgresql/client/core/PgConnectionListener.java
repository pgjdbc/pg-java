package org.postgresql.client.core;

import java.util.List;

/**
 * The event SPI for a connection: lifecycle, server notices, asynchronous
 * notifications, and runtime parameter changes. Every method has a no-op default, so
 * implementations override only what they need. Wired into the executor from the start
 * (ADR-0007; the async-message channel is central, not an afterthought).
 *
 * <p>Callbacks run on the application's calling thread inside driver calls; they must
 * not block on the same connection (the connection is busy) or perform slow work.
 */
public interface PgConnectionListener {

    /** A listener that ignores every event. */
    PgConnectionListener NO_OP = new PgConnectionListener() {};

    /** Invoked after a connection completes startup and is ready for queries. */
    default void onConnectionOpened() {}

    /** Invoked after a connection is closed (gracefully or because it broke). */
    default void onConnectionClosed() {}

    /** A non-fatal {@code NoticeResponse} arrived. */
    default void onNotice(PgNotice notice) {}

    /** A {@code LISTEN/NOTIFY} notification arrived. */
    default void onNotification(PgNotification notification) {}

    /** A runtime {@code ParameterStatus} report or change (for example {@code TimeZone}). */
    default void onParameterStatus(String name, String value) {}

    /** Returns a listener that fans every event out to {@code listeners}, in order. */
    static PgConnectionListener of(PgConnectionListener... listeners) {
        List<PgConnectionListener> targets = List.of(listeners);
        return new PgConnectionListener() {
            @Override
            public void onConnectionOpened() {
                targets.forEach(PgConnectionListener::onConnectionOpened);
            }

            @Override
            public void onConnectionClosed() {
                targets.forEach(PgConnectionListener::onConnectionClosed);
            }

            @Override
            public void onNotice(PgNotice notice) {
                targets.forEach(listener -> listener.onNotice(notice));
            }

            @Override
            public void onNotification(PgNotification notification) {
                targets.forEach(listener -> listener.onNotification(notification));
            }

            @Override
            public void onParameterStatus(String name, String value) {
                targets.forEach(listener -> listener.onParameterStatus(name, value));
            }
        };
    }
}
