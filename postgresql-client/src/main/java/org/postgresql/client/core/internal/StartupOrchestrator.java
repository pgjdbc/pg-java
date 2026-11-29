package org.postgresql.client.core.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.ChannelBindingMode;
import org.postgresql.client.core.HostAndPort;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.PgConnectionListener;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgServerMessage;
import org.postgresql.client.core.RequireAuth;
import org.postgresql.client.core.auth.AuthExchange;
import org.postgresql.client.core.auth.Authenticator;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.message.AuthenticationRequest;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.FrontendMessage;
import org.postgresql.client.protocol.message.NegotiateProtocolVersion;
import org.postgresql.client.protocol.message.NoticeResponse;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.StartupMessage;

/**
 * Drives the PostgreSQL startup handshake over a {@link Transport} (ADR-0004): it sends
 * the {@code StartupMessage} at the configured protocol version, dispatches authentication
 * requests to an {@link Authenticator}, accumulates {@code ParameterStatus} and the
 * {@code BackendKeyData} until {@code ReadyForQuery}, and maps a FATAL {@code ErrorResponse}
 * to an authentication or connection exception. The negotiated protocol version is recorded
 * for later cancellation.
 *
 * <p>Orchestration is ordinary blocking code that explicitly tracks protocol state; it is
 * single-threaded per connection (ADR-0001, ADR-0005).
 */
public final class StartupOrchestrator implements AuthExchange {

    /**
     * Ceiling on distinct session parameters accepted during startup. The server chooses how many
     * {@code ParameterStatus} messages to send and each one keeps a map entry alive, so this is the
     * one place startup can be made to allocate without limit by a peer that has not authenticated
     * anything yet. Two orders of magnitude above what a real server reports.
     */
    private static final int MAX_STARTUP_PARAMETERS = 2048;

    /**
     * Messages startup reads before giving up. Each read succeeds, so socketTimeout never fires, and
     * loginTimeout is off by default: a peer repeating password requests or notices would otherwise
     * hold the handshake open forever. Room for the parameter cap plus a long notice stream.
     */
    private static final int MAX_STARTUP_MESSAGES = 2 * MAX_STARTUP_PARAMETERS + 1024;

    /**
     * Message length limit until AuthenticationOk, so a peer that has authenticated nothing cannot
     * make the driver buffer up to the configured maximum. libpq refuses a message of a type outside
     * VALID_LONG_MESSAGE_TYPE longer than 30000 bytes; none of the pre-authentication types is one.
     */
    private static final int MAX_PRE_AUTH_MESSAGE_LENGTH = 30000;

    private final WireChannel channel;
    private final PgConnectionConfig config;
    private final HostAndPort host;
    private final Authenticator authenticator;
    private final PgConnectionListener listener;
    private final int requestedVersionCode;

    /** Whether the server answered with {@code NegotiateProtocolVersion}; see {@link #mapStartupError}. */
    private boolean negotiationOffered;

    public StartupOrchestrator(
            WireChannel channel,
            PgConnectionConfig config,
            HostAndPort host,
            Authenticator authenticator,
            PgConnectionListener listener) {
        this(
                channel,
                config,
                host,
                authenticator,
                listener,
                config.protocolVersionPolicy().requestedVersionCode());
    }

    /**
     * Runs the handshake requesting {@code requestedVersionCode} rather than the configured policy's
     * version. Used for the downgrade retry: a server too old to answer
     * {@code NegotiateProtocolVersion} rejects an unknown minor version outright, and the caller
     * reconnects at 3.0 (see {@link ProtocolVersionUnsupportedException}).
     */
    public StartupOrchestrator(
            WireChannel channel,
            PgConnectionConfig config,
            HostAndPort host,
            Authenticator authenticator,
            PgConnectionListener listener,
            int requestedVersionCode) {
        this.channel = channel;
        this.config = config;
        this.host = host;
        this.authenticator = authenticator;
        this.listener = listener;
        this.requestedVersionCode = requestedVersionCode;
    }

    /** Runs the handshake and returns the established session state. */
    public StartupResult run() {
        send(new StartupMessage(requestedVersionCode, buildParameters()));

        Map<String, String> parameters = new LinkedHashMap<>();
        BackendKeyData backendKeyData = null;
        int negotiatedVersion = requestedVersionCode;
        boolean credentialRequested = false;
        boolean authenticated = false;

        // cleanup() zeroes any driver-owned secret the authenticator holds across calls (the SCRAM
        // exchange); the finally guarantees it runs on a failed login too, not only on success.
        int messages = 0;
        channel.limitMessageLength(MAX_PRE_AUTH_MESSAGE_LENGTH);
        try {
            while (true) {
                if (++messages > MAX_STARTUP_MESSAGES) {
                    throw new PgConnectionException(
                            "the server sent more than " + MAX_STARTUP_MESSAGES + " messages during startup");
                }
                BackendMessage message = readNext();
                switch (message) {
                    case AuthenticationRequest.Ok ignored -> {
                        channel.clearMessageLengthLimit();
                        authenticator.authenticationOk();
                        // authentication succeeded; enforce require_auth for the trust (no-credential) case
                        if (!credentialRequested) {
                            enforceRequireAuth(AuthMethod.NONE);
                            enforceChannelBinding(AuthMethod.NONE);
                        }
                        authenticated = true;
                    }
                    case AuthenticationRequest request -> {
                        AuthMethod method = AuthMethod.of(request);
                        enforceRequireAuth(method);
                        enforceChannelBinding(method);
                        credentialRequested = true;
                        authenticator.handle(request, this);
                    }
                    case ParameterStatus status -> {
                        requireAuthenticated(authenticated, status);
                        // Bounded: everything else read during startup is consumed and dropped, but a
                        // ParameterStatus adds a map entry, so an unauthenticated peer could otherwise
                        // make the driver allocate without limit before the login even completes. A real
                        // server reports about twenty.
                        if (!parameters.containsKey(status.name()) && parameters.size() >= MAX_STARTUP_PARAMETERS) {
                            throw new PgConnectionException("the server reported more than " + MAX_STARTUP_PARAMETERS
                                    + " session parameters during startup; refusing to keep buffering them");
                        }
                        parameters.put(status.name(), status.value());
                    }
                    case BackendKeyData keyData -> {
                        requireAuthenticated(authenticated, keyData);
                        backendKeyData = keyData;
                    }
                    case NegotiateProtocolVersion negotiate -> negotiatedVersion = handleNegotiation(negotiate);
                    case NoticeResponse notice -> listener.onNotice(ServerErrors.toNotice(notice.fields()));
                    case ErrorResponse error -> throw mapStartupError(error);
                    case ReadyForQuery ready -> {
                        requireAuthenticated(authenticated, ready);
                        return new StartupResult(parameters, backendKeyData, negotiatedVersion, ready.status());
                    }
                    default ->
                        throw new PgConnectionException("unexpected message during startup: "
                                + message.getClass().getSimpleName());
                }
            }
        } finally {
            channel.clearMessageLengthLimit();
            authenticator.cleanup();
        }
    }

    /**
     * Refuses the post-authentication messages until {@code AuthenticationOk} has arrived. A peer
     * that skips authentication altogether would otherwise complete startup without ever reaching
     * the {@code AuthenticationOk} arm, where {@code require_auth} and {@code channelBinding=require}
     * are enforced. libpq rejects anything but an authentication request or an error at this point.
     */
    private static void requireAuthenticated(boolean authenticated, BackendMessage message) {
        if (!authenticated) {
            throw new PgConnectionException("expected authentication request from server, but received "
                    + message.getClass().getSimpleName());
        }
    }

    private List<StartupMessage.Parameter> buildParameters() {
        List<StartupMessage.Parameter> parameters = new ArrayList<>();
        parameters.add(new StartupMessage.Parameter("user", config.user()));
        parameters.add(new StartupMessage.Parameter("database", config.database()));
        if (config.applicationName() != null) {
            parameters.add(new StartupMessage.Parameter("application_name", config.applicationName()));
        }
        if (config.forceSessionDefaults()) {
            parameters.add(new StartupMessage.Parameter("client_encoding", "UTF8"));
            parameters.add(new StartupMessage.Parameter("DateStyle", "ISO"));
            parameters.add(new StartupMessage.Parameter("IntervalStyle", "iso_8601"));
        }
        config.runtimeParameters().forEach((name, value) -> parameters.add(new StartupMessage.Parameter(name, value)));
        if (config.options() != null) {
            parameters.add(new StartupMessage.Parameter("options", config.options()));
        }
        return parameters;
    }

    private int handleNegotiation(NegotiateProtocolVersion negotiate) {
        negotiationOffered = true;
        if (!config.protocolVersionPolicy().allowsNegotiationFallback()) {
            throw new PgConnectionException("server does not support the requested protocol version "
                    + "and protocol-version fallback is not enabled");
        }
        // A negotiation can only go down. Anything else is a broken or hostile peer claiming a
        // version we never offered, which would switch on protocol features the session never
        // agreed to; libpq refuses it the same way.
        // The field is documented as the newest minor version, but servers send a whole version
        // code (3 << 16 | minor), and libpq reads it as one.
        int offered = ProtocolConstants.protocolMinor(requestedVersionCode);
        int version = negotiate.newestMinorVersion();
        int major = ProtocolConstants.protocolMajor(version);
        int minor = ProtocolConstants.protocolMinor(version);
        if (major != 3 || minor >= offered) {
            throw new PgConnectionException("invalid protocol negotiation: the server offered " + major + "." + minor
                    + " in reply to a request for 3." + offered);
        }
        return version;
    }

    /** Rejects an authentication method the {@code require_auth} policy does not permit. */
    private void enforceRequireAuth(AuthMethod method) {
        RequireAuth requireAuth = config.requireAuth();
        if (requireAuth != null && !requireAuth.allows(method)) {
            throw new PgAuthenticationException("authentication method '" + method.token()
                    + "' is not permitted by require_auth (" + requireAuth + ")");
        }
    }

    /**
     * Fails closed when {@code channelBinding=require} and the server picked an authentication
     * path that can never be channel-bound: md5, cleartext, or no authentication at all
     * (trust). Mirrors libpq's {@code channel_binding=require}. The SCRAM exchange itself
     * enforces the PLUS (channel-bound) variant, so passing SCRAM through here is not a hole;
     * this closes the downgrade where an old server (or an interceptor) swaps in a weaker
     * method that would otherwise complete without any binding.
     */
    private void enforceChannelBinding(AuthMethod method) {
        if (config.channelBinding() == ChannelBindingMode.REQUIRE && method != AuthMethod.SCRAM) {
            throw new PgAuthenticationException("channelBinding=require but the server "
                    + (method == AuthMethod.NONE
                            ? "did not authenticate the client"
                            : "requested '" + method.token() + "' authentication, which cannot be channel-bound")
                    + " (possible downgrade attack)");
        }
    }

    private PgException mapStartupError(ErrorResponse error) {
        PgServerMessage serverMessage = ServerErrors.toServerMessage(error.fields());
        if (protocolVersionRejected(serverMessage)) {
            return new ProtocolVersionUnsupportedException(serverMessage);
        }
        if ("28".equals(serverMessage.sqlStateClass())) {
            return new PgAuthenticationException(serverMessage);
        }
        return new PgConnectionException(serverMessage);
    }

    /**
     * Whether this startup failure is the server refusing the requested protocol minor version
     * outright, so reconnecting at 3.0 is worth a try.
     *
     * <p>{@code NegotiateProtocolVersion} only arrived in PostgreSQL 9.3. Older servers answer an
     * unknown minor version with a FATAL {@code 0A000} ("unsupported frontend protocol 3.2: server
     * supports 1.0 to 3.0") and close the connection, so {@code protocolVersion=latest} -- documented
     * as "request 3.2, accept a downgrade" -- failed outright on 9.1 and 9.2, both inside ADR-0004's
     * supported range. libpq handles this the same way, by SQLSTATE rather than message text (which
     * the server translates under {@code lc_messages}).
     *
     * <p>Three conditions, all necessary: we asked for something newer than 3.0, the policy permits a
     * downgrade (an explicit {@code protocolVersion=3.2} still fails closed), and the server never
     * sent {@code NegotiateProtocolVersion} -- if it did, we already downgraded and this error is
     * about something else entirely.
     */
    private boolean protocolVersionRejected(PgServerMessage serverMessage) {
        return ProtocolConstants.protocolMinor(requestedVersionCode) > 0
                && config.protocolVersionPolicy().allowsNegotiationFallback()
                && !negotiationOffered
                && SqlStates.FEATURE_NOT_SUPPORTED.equals(serverMessage.sqlState());
    }

    @Override
    public void send(FrontendMessage message) {
        // Every message an authenticator sends here carries credential material (a cleartext/MD5
        // PasswordMessage, or a SASL response derived from the password), so scrub the encoder buffer
        // once it is on the wire rather than leaving the secret in the reusable buffer (ADR-0010, F10).
        channel.send(message);
        channel.zeroizeSendBuffer();
    }

    @Override
    public PgConnectionConfig config() {
        return config;
    }

    @Override
    public @Nullable String host() {
        return host == null ? null : host.host();
    }

    @Override
    public int port() {
        return host == null ? -1 : host.port();
    }

    @Override
    public boolean isTls() {
        return channel.isTls();
    }

    @Override
    public byte @Nullable [] channelBindingData() {
        return channel.channelBindingData();
    }

    private BackendMessage readNext() {
        return channel.next();
    }
}
