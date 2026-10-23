package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.auth.Authenticator;
import org.postgresql.client.core.auth.StandardAuthenticator;
import org.postgresql.client.core.internal.LogText;
import org.postgresql.client.core.internal.ProtocolVersionUnsupportedException;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.SocketTransport;
import org.postgresql.client.core.transport.Transport;
import org.postgresql.client.core.transport.UnixSocketTransport;
import org.postgresql.client.protocol.ProtocolConstants;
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
 * the verify modes demand TLS and fail closed if it cannot be established. The fallback covers
 * only the transport: once startup begins, a failure ends the connect attempt rather than
 * resending the credential over the next transport.
 *
 * <p>With multiple hosts it tries them in order (or shuffled when load-balancing) and fails
 * over on a connect error, honoring {@code targetServerType} (Phase 20). A host that is empty
 * or an absolute path uses a Unix-domain socket (always plaintext: a local socket needs no
 * transport encryption).
 */
public final class PgConnections {

    private static final Logger LOG = LoggerFactory.getLogger(PgConnections.class);

    private PgConnections() {}

    public static PgConnection connect(PgConnectionConfig config) {
        return connect(config, new StandardAuthenticator(), PgConnectionListener.NO_OP);
    }

    public static PgConnection connect(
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
                    // The message can be a server's FATAL text.
                    LOG.debug("connect attempt to {} failed: {}", host, LogText.escape(e.getMessage()));
                    if (connection != null) {
                        connection.close();
                    }
                }
            }
        }
        throw lastFailure != null ? lastFailure : new PgConnectionException("could not connect to any of " + hosts);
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

    /**
     * Connects to a single host: selects the transport, negotiates TLS, runs startup. The whole
     * handshake (TCP/TLS, startup, and auth) is bounded by {@code loginTimeout} via a
     * {@link LoginDeadline}; on expiry the in-progress transport is aborted and the failure is
     * reported as a {@link PgTimeoutException}. The deadline is per host attempt, mirroring the
     * per-host {@code connectTimeout}.
     */
    private static CoreConnection connectSingle(
            HostAndPort host, PgConnectionConfig config, Authenticator authenticator, PgConnectionListener listener) {
        LoginDeadline deadline = LoginDeadline.start(config.loginTimeout());
        boolean disarmed = false;
        try {
            CoreConnection connection;
            try {
                connection = handshakeWithProtocolFallback(host, config, authenticator, listener, deadline);
            } catch (RuntimeException e) {
                disarmed = true;
                if (deadline != null && deadline.finish()) {
                    throw loginTimedOut(host, config.loginTimeout(), e);
                }
                throw e;
            }
            // Succeeded, but the deadline may have fired in the window before we cancel it; in that
            // race the transport was closed under us, so discard the (now broken) connection.
            disarmed = true;
            if (deadline != null && deadline.finish()) {
                connection.close();
                throw loginTimedOut(host, config.loginTimeout(), null);
            }
            return connection;
        } finally {
            // Backstop: if the handshake threw something other than a RuntimeException (an Error, e.g.
            // an assertion or a StackOverflowError from a codec), neither branch above ran finish(),
            // so the login timer would stay armed and later interrupt a thread that has moved on to
            // unrelated work (A7-F8). Disarm it here on every non-RuntimeException exit.
            if (!disarmed && deadline != null) {
                deadline.finish();
            }
        }
    }

    /**
     * Runs the handshake, retrying once at protocol 3.0 if the server refused the requested version
     * outright (ADR-0004). PostgreSQL 9.1 and 9.2 predate {@code NegotiateProtocolVersion}: they
     * answer an unknown minor version with a FATAL error and close the connection, so the retry
     * needs a fresh socket rather than an in-band downgrade. libpq reconnects the same way.
     *
     * <p>Only {@code protocolVersion=latest} gets here -- an explicit {@code 3.2} fails closed
     * ({@code StartupOrchestrator.protocolVersionRejected}). The retry runs under the same login
     * deadline, so a downgrade cannot double the connect budget.
     */
    private static CoreConnection handshakeWithProtocolFallback(
            HostAndPort host,
            PgConnectionConfig config,
            Authenticator authenticator,
            PgConnectionListener listener,
            @Nullable LoginDeadline deadline) {
        int requested = config.protocolVersionPolicy().requestedVersionCode();
        try {
            return openHandshake(host, config, authenticator, listener, deadline, requested);
        } catch (ProtocolVersionUnsupportedException e) {
            LOG.debug(
                    "server at {} refused protocol {}.{}; reconnecting at 3.0",
                    host,
                    ProtocolConstants.protocolMajor(requested),
                    ProtocolConstants.protocolMinor(requested));
            return openHandshake(host, config, authenticator, listener, deadline, ProtocolConstants.PROTOCOL_3_0);
        }
    }

    private static CoreConnection openHandshake(
            HostAndPort host,
            PgConnectionConfig config,
            Authenticator authenticator,
            PgConnectionListener listener,
            @Nullable LoginDeadline deadline,
            int requestedVersionCode) {
        if (isUnixSocket(host.host())) {
            Transport transport =
                    UnixSocketTransport.connect(UnixSocketTransport.postgresSocketPath(host.host(), host.port()));
            if (deadline != null) {
                deadline.track(transport);
            }
            return assemble(transport, host, config, authenticator, listener, requestedVersionCode);
        }
        return connectTcp(host, config, authenticator, listener, deadline, requestedVersionCode);
    }

    private static PgTimeoutException loginTimedOut(
            HostAndPort host, java.time.@Nullable Duration timeout, @Nullable Throwable cause) {
        String message = "login to " + host + " timed out after " + timeout;
        return cause == null ? new PgTimeoutException(message) : new PgTimeoutException(message, cause);
    }

    private static CoreConnection connectTcp(
            HostAndPort host,
            PgConnectionConfig config,
            Authenticator authenticator,
            PgConnectionListener listener,
            @Nullable LoginDeadline deadline,
            int requestedVersionCode) {
        if (config.sslNegotiation() == SslNegotiation.DIRECT
                && !config.sslMode().requiresEncryption()) {
            throw new PgConfigurationException(
                    "sslnegotiation=direct requires sslmode=require or stronger (there is no plaintext fallback)");
        }
        List<Boolean> attempts = sslAttempts(config.sslMode());
        RuntimeException lastFailure = null;
        for (int i = 0; i < attempts.size(); i++) {
            boolean useSsl = attempts.get(i);
            boolean hasMoreAttempts = i < attempts.size() - 1;
            // The login deadline is a one-shot wall-clock timer over the WHOLE handshake. Once it
            // has fired, a further attempt would run with no deadline at all -- against a server
            // that accepts TCP but never answers, that attempt blocks forever (the deadline
            // already closed the previous transport, which is what surfaced as lastFailure). Stop
            // retrying and let connectSingle map the failure to a PgTimeoutException.
            if (deadline != null && deadline.expired()) {
                break;
            }
            Transport transport;
            try {
                transport = openTransport(host, config, useSsl, deadline);
            } catch (SslDeclinedRetry retry) {
                // server declined TLS under prefer; fall through to the plaintext attempt
                lastFailure = retry.cause;
                continue;
            } catch (RuntimeException e) {
                if (!hasMoreAttempts) {
                    throw e;
                }
                lastFailure = e;
                continue;
            }
            // Startup and authentication run outside the retry: once the StartupMessage is on the
            // wire the credential has left the process, and retrying on the next attempt would
            // resend it over a weaker transport (under prefer, in cleartext). Only a failure to
            // establish the transport itself is retryable. libpq scopes its non-SSL retry the same
            // way. A ProtocolVersionUnsupportedException from here also propagates untouched, so
            // the 3.0 downgrade reconnect handles it rather than the SSL fallback.
            return assemble(transport, host, config, authenticator, listener, requestedVersionCode);
        }
        throw lastFailure != null ? lastFailure : new PgConnectionException("failed to connect to " + host);
    }

    /** Establishes one attempt's transport: the TCP socket plus TLS where the attempt calls for it. */
    private static Transport openTransport(
            HostAndPort host, PgConnectionConfig config, boolean useSsl, @Nullable LoginDeadline deadline) {
        SocketTransport plain = SocketTransport.connect(
                host, config.connectTimeout(), config.socketTimeout(), true, true, SocketFactories.create(config));
        // Track the plain socket: TLS layers an SSLSocket over this same socket and the startup
        // exchange runs through it, so closing it aborts every later phase of the handshake.
        if (deadline != null) {
            deadline.track(plain);
        }
        try {
            return useSsl ? negotiateTls(plain, config, host) : plain;
        } catch (RuntimeException e) {
            plain.close();
            throw e;
        }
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
            Transport transport,
            HostAndPort host,
            PgConnectionConfig config,
            Authenticator authenticator,
            PgConnectionListener listener,
            int requestedVersionCode) {
        try {
            WireChannel channel = new WireChannel(transport, config.sizeLimits());
            StartupResult startup =
                    new StartupOrchestrator(channel, config, host, authenticator, listener, requestedVersionCode).run();
            CoreConnection connection = new CoreConnection(channel, config, startup, host, listener);
            connection.bootstrapSession();
            warnIfUnauthenticatedTransport(host, config.sslMode(), channel.isTls());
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
    private static final List<Boolean> PLAINTEXT_ONLY = List.of(false);

    private static final List<Boolean> PLAINTEXT_THEN_TLS = List.of(false, true);
    private static final List<Boolean> TLS_THEN_PLAINTEXT = List.of(true, false);
    private static final List<Boolean> TLS_ONLY = List.of(true);

    private static List<Boolean> sslAttempts(SslMode mode) {
        return switch (mode) {
            case DISABLE -> PLAINTEXT_ONLY;
            case ALLOW -> PLAINTEXT_THEN_TLS;
            case PREFER -> TLS_THEN_PLAINTEXT;
            case REQUIRE, VERIFY_CA, VERIFY_FULL -> TLS_ONLY;
        };
    }

    private static boolean isUnixSocket(String host) {
        return host.isEmpty() || host.startsWith("/");
    }

    /** Emits a one-time connect warning (once per assembled connection) if the transport is unauthenticated. */
    private static void warnIfUnauthenticatedTransport(HostAndPort host, SslMode mode, boolean tls) {
        String message = unauthenticatedTransportWarning(host, mode, tls, isUnixSocket(host.host()));
        if (message != null) {
            LOG.warn(message);
        }
    }

    /**
     * The warning for an unauthenticated session, or {@code null} when the transport is authenticated
     * or the user explicitly opted out. Unix sockets (local) and {@code sslmode=disable} are explicit
     * choices, and {@code verify-ca}/{@code verify-full} validate the server; every other mode leaves
     * the session either plaintext or encrypted-but-unvalidated (so {@code require} encrypts but does
     * NOT authenticate). Package-private for direct unit testing (ADR-0009, N2.3).
     */
    static @Nullable String unauthenticatedTransportWarning(
            HostAndPort host, SslMode mode, boolean tls, boolean unixSocket) {
        if (unixSocket || mode == SslMode.DISABLE || mode.verifiesCertificate()) {
            return null;
        }
        String modeName = mode.name().toLowerCase(java.util.Locale.ROOT);
        if (tls) {
            return "TLS is active but the server certificate was NOT validated (sslmode=" + modeName
                    + "): the connection to " + host + " is encrypted but the server is unauthenticated and"
                    + " exposed to man-in-the-middle interception. For authenticated TLS set"
                    + " sslmode=verify-full and channel_binding=require.";
        }
        return "The connection to " + host + " is NOT encrypted (sslmode=" + modeName
                + "): traffic and credentials are sent in cleartext. For an authenticated, encrypted"
                + " connection set sslmode=verify-full and channel_binding=require.";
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
