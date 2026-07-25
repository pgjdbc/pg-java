package org.postgresql.client.protocol.message;

/**
 * Backend {@code NoData} ('n'): the statement or portal just described produces no
 * result rows (for example a DML statement without {@code RETURNING}). The message
 * has an empty payload.
 */
public record NoData() implements BackendMessage {

    private static final NoData INSTANCE = new NoData();

    /** Returns the singleton instance; the message carries no data. */
    public static NoData decode() {
        return INSTANCE;
    }
}
