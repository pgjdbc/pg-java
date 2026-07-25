package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code NotificationResponse} ('A'): an asynchronous {@code LISTEN/NOTIFY}
 * notification. The notifying backend's process ID, the channel name, and the
 * payload (an empty string if {@code NOTIFY} was sent without one).
 */
public record NotificationResponse(int processId, String channel, String payload) implements BackendMessage {

    public static NotificationResponse decode(PgReadBuffer payload) {
        int processId = payload.readInt();
        String channel = payload.readCString();
        String message = payload.readCString();
        return new NotificationResponse(processId, channel, message);
    }
}
