package org.postgresql.client.core;

/**
 * An asynchronous {@code LISTEN/NOTIFY} notification (the native-API view of a server
 * {@code NotificationResponse}).
 *
 * @param processId the notifying backend's process ID
 * @param channel the notification channel name
 * @param payload the payload, or an empty string if {@code NOTIFY} carried none
 */
public record PgNotification(int processId, String channel, String payload) {}
