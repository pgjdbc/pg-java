package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.auth.Authenticator;
import com.jackdb.pgjava.core.auth.TrustAuthenticator;
import com.jackdb.pgjava.core.transport.SocketTransport;
import com.jackdb.pgjava.core.transport.Transport;
import com.jackdb.pgjava.core.transport.UnixSocketTransport;

/**
 * Entry point for opening core connections: it selects a transport, runs the startup
 * handshake, and returns a live {@link CoreConnection}.
 *
 * <p>Multi-host connection strings parse but are rejected here until multi-host support
 * lands (Phase 20). A host that is empty or an absolute path uses a Unix-domain socket.
 */
public final class PgConnections {

    private PgConnections() {}

    public static CoreConnection connect(PgConnectionConfig config) {
        return connect(config, TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP);
    }

    public static CoreConnection connect(
            PgConnectionConfig config, Authenticator authenticator, PgConnectionListener listener) {
        if (config.isMultiHost()) {
            throw new PgConfigurationException("connecting with more than one host is not yet supported (Phase 20)");
        }
        Transport transport = openTransport(config);
        try {
            WireChannel channel = new WireChannel(transport, config.sizeLimits());
            StartupResult startup = new StartupOrchestrator(channel, config, authenticator, listener).run();
            listener.onConnectionOpened();
            return new CoreConnection(channel, config, startup, listener);
        } catch (RuntimeException e) {
            transport.close();
            throw e;
        }
    }

    private static Transport openTransport(PgConnectionConfig config) {
        HostAndPort host = config.firstHost();
        if (isUnixSocket(host.host())) {
            return UnixSocketTransport.connect(UnixSocketTransport.postgresSocketPath(host.host(), host.port()));
        }
        return SocketTransport.connect(host, config.connectTimeout(), config.socketTimeout(), true, true);
    }

    private static boolean isUnixSocket(String host) {
        return host.isEmpty() || host.startsWith("/");
    }
}
