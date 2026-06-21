package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.auth.Authenticator;
import com.jackdb.pgjava.core.auth.StandardAuthenticator;
import com.jackdb.pgjava.core.transport.SocketTransport;
import com.jackdb.pgjava.core.transport.Transport;
import com.jackdb.pgjava.core.transport.UnixSocketTransport;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point for opening core connections: it selects a transport, negotiates TLS where
 * the {@link SslMode} calls for it, runs the startup handshake, and returns a live
 * {@link CoreConnection}.
 *
 * <p>For TCP hosts the {@link SslMode} drives an ordered set of attempts (the
 * prefer/allow reconnect dance, ADR-0009): {@code prefer} tries TLS first and falls back to
 * plaintext; {@code allow} tries plaintext first and falls back to TLS; {@code require} and
 * the verify modes demand TLS and fail closed if it cannot be established.
 *
 * <p>With multiple hosts it tries them in order (or shuffled when load-balancing) and fails
 * over on a connect error, honoring {@code targetServerType} (Phase 20). A host that is empty
 * or an absolute path uses a Unix-domain socket (always plaintext: a local socket needs no
 * transport encryption).
 */
public final class PgConnections {

    private static final Logger LOG = LoggerFactory.getLogger(PgConnections.class);

    private PgConnections() {}

    public static CoreConnection connect(PgConnectionConfig config) {
        return connect(config, new StandardAuthenticator(), PgConnectionListener.NO_OP);
    }

    public static CoreConnection connect(
            PgConnectionConfig config, Authenticator authenticator, PgConnectionListener listener) {
        List<HostAndPort> hosts = orderedHosts(config);
        TargetServerType target = config.targetServerType();
        // Preferred types make two passes: the preferred server type, then any server.
        boolean[] relaxedPasses = target.isPreferred() ? new boolean[] {false, true} : new boolean[] {false};
        RuntimeException lastFailure = null;
        for (boolean relaxed : relaxedPasses) {
            for (HostAndPort host : hosts) {
                CoreConnection connection = null;
                try {
                    connection = connectSingle(host, config, authenticator, listener);
                    if (relaxed || target == TargetServerType.ANY || target.accepts(isServerReadOnly(connection))) {
                        LOG.debug("connected to {} (database={}, user={})", host, config.database(), config.user());
                        return connection;
                    }
                    connection.close(); // wrong server type for this pass; try the next host
                } catch (RuntimeException e) {
                    lastFailure = e;
                    LOG.debug("connect attempt to {} failed: {}", host, e.getMessage());
                    if (connection != null) {
                        connection.close();
                    }
                }
            }
        }
        throw lastFailure != null
                ? lastFailure
                : new PgConnectionException("could not connect to any of " + hosts);
    }

    /** The hosts in connect order, shuffled when load-balancing is enabled. */
    private static List<HostAndPort> orderedHosts(PgConnectionConfig config) {
        List<HostAndPort> hosts = new ArrayList<>(config.hosts());
        if (config.loadBalanceHosts() && hosts.size() > 1) {
            Collections.shuffle(hosts);
        }
        return hosts;
    }

    /** Whether the connected server reports {@code transaction_read_only = on} (a standby). */
    private static boolean isServerReadOnly(CoreConnection connection) {
        try (PgResultStream stream = connection.execute("show transaction_read_only")) {
            return stream.next() && "on".equalsIgnoreCase(stream.currentRow().getString(1));
        }
    }

    /** Connects to a single host: selects the transport, negotiates TLS, runs startup. */
    private static CoreConnection connectSingle(
            HostAndPort host, PgConnectionConfig config, Authenticator authenticator, PgConnectionListener listener) {
        if (isUnixSocket(host.host())) {
            Transport transport =
                    UnixSocketTransport.connect(UnixSocketTransport.postgresSocketPath(host.host(), host.port()));
            return assemble(transport, config, authenticator, listener);
        }
        return connectTcp(host, config, authenticator, listener);
    }

    private static CoreConnection connectTcp(
            HostAndPort host, PgConnectionConfig config, Authenticator authenticator, PgConnectionListener listener) {
        if (config.sslNegotiation() == SslNegotiation.DIRECT && !config.sslMode().requiresEncryption()) {
            throw new PgConfigurationException(
                    "sslnegotiation=direct requires sslmode=require or stronger (there is no plaintext fallback)");
        }
        List<Boolean> attempts = sslAttempts(config.sslMode());
        RuntimeException lastFailure = null;
        for (int i = 0; i < attempts.size(); i++) {
            boolean useSsl = attempts.get(i);
            boolean hasMoreAttempts = i < attempts.size() - 1;
            try {
                return openTcp(host, config, authenticator, listener, useSsl, hasMoreAttempts);
            } catch (SslDeclinedRetry retry) {
                // server declined TLS under prefer; fall through to the plaintext attempt
                lastFailure = retry.cause;
            } catch (RuntimeException e) {
                if (!hasMoreAttempts) {
                    throw e;
                }
                lastFailure = e;
            }
        }
        throw lastFailure != null
                ? lastFailure
                : new PgConnectionException("failed to connect to " + host);
    }

    private static CoreConnection openTcp(
            HostAndPort host,
            PgConnectionConfig config,
            Authenticator authenticator,
            PgConnectionListener listener,
            boolean useSsl,
            boolean hasMoreAttempts) {
        SocketTransport plain =
                SocketTransport.connect(host, config.connectTimeout(), config.socketTimeout(), true, true);
        Transport transport;
        try {
            transport = useSsl ? negotiateTls(plain, config, host) : plain;
        } catch (RuntimeException e) {
            plain.close();
            throw e;
        }
        return assemble(transport, config, authenticator, listener);
    }

    /** Negotiates TLS for an attempt; on a non-required decline raises {@link SslDeclinedRetry}. */
    private static Transport negotiateTls(SocketTransport plain, PgConnectionConfig config, HostAndPort host) {
        if (config.sslNegotiation() == SslNegotiation.DIRECT) {
            // PG17+ direct TLS: start the handshake immediately, no SSLRequest round trip.
            return TlsNegotiator.upgrade(plain, config, host.host(), host.port());
        }
        Transport tls = TlsNegotiator.negotiate(plain, config, host.host(), host.port());
        if (tls != null) {
            return tls;
        }
        PgTlsException declined = new PgTlsException("server does not support TLS but sslmode requires it");
        if (config.sslMode().requiresEncryption()) {
            throw declined;
        }
        // prefer/allow: retry without TLS
        throw new SslDeclinedRetry(declined);
    }

    private static CoreConnection assemble(
            Transport transport, PgConnectionConfig config, Authenticator authenticator, PgConnectionListener listener) {
        try {
            WireChannel channel = new WireChannel(transport, config.sizeLimits());
            StartupResult startup = new StartupOrchestrator(channel, config, authenticator, listener).run();
            CoreConnection connection = new CoreConnection(channel, config, startup, listener);
            connection.bootstrapSession();
            listener.onConnectionOpened();
            return connection;
        } catch (RuntimeException e) {
            transport.close();
            throw e;
        }
    }

    /**
     * The ordered TLS preference for a mode: each element is whether that attempt uses TLS.
     * {@code prefer}/{@code allow} carry a fallback attempt (the reconnect dance).
     */
    private static List<Boolean> sslAttempts(SslMode mode) {
        return switch (mode) {
            case DISABLE -> List.of(false);
            case ALLOW -> List.of(false, true);
            case PREFER -> List.of(true, false);
            case REQUIRE, VERIFY_CA, VERIFY_FULL -> List.of(true);
        };
    }

    private static boolean isUnixSocket(String host) {
        return host.isEmpty() || host.startsWith("/");
    }

    /** Signals that the server declined TLS under a non-required mode, so the dance retries. */
    private static final class SslDeclinedRetry extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient RuntimeException cause;

        SslDeclinedRetry(RuntimeException cause) {
            super(null, null, false, false);
            this.cause = cause;
        }
    }
}
