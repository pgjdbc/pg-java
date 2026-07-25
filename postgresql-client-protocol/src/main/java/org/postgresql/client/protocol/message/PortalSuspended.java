package org.postgresql.client.protocol.message;

/**
 * Backend {@code PortalSuspended} ('s'): an {@code Execute} with a row limit stopped
 * because the limit was reached and more rows remain; the portal can be executed
 * again to fetch the next batch (ADR-0005 bounded portal fetches). Empty payload.
 */
public record PortalSuspended() implements BackendMessage {

    private static final PortalSuspended INSTANCE = new PortalSuspended();

    public static PortalSuspended decode() {
        return INSTANCE;
    }
}
