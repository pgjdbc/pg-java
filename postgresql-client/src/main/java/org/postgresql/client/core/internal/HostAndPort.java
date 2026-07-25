package org.postgresql.client.core.internal;

import org.postgresql.client.core.PgConfigurationException;

/**
 * A target host and TCP port. For a Unix-domain socket the {@code host} is a directory
 * path (empty or absolute); see the socket transport (Phase 5).
 */
public record HostAndPort(String host, int port) {

    public static final int DEFAULT_PORT = 5432;

    public HostAndPort {
        if (host == null) {
            throw new PgConfigurationException("host is null");
        }
        if (port < 1 || port > 65535) {
            throw new PgConfigurationException("port out of range (1..65535): " + port);
        }
    }

    /** A host on the default PostgreSQL port. */
    public static HostAndPort of(String host) {
        return new HostAndPort(host, DEFAULT_PORT);
    }
}
