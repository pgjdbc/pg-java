package org.postgresql;

/**
 * pgjdbc-compatible asynchronous notification (N4.3), returned by
 * {@link PGConnection#getNotifications()}. Mirrors {@code org.postgresql.PGNotification} so ported
 * pgjdbc code that reads {@code LISTEN}/{@code NOTIFY} messages compiles and runs unchanged.
 */
public interface PGNotification {

    /** The notification channel name (the {@code NOTIFY} channel). */
    String getName();

    /** The process ID of the backend that sent the notification. */
    int getPID();

    /** The notification payload, or an empty string if {@code NOTIFY} carried none. */
    String getParameter();
}
