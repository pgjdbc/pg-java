package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private final WireChannel channel;
    private final PgConnectionConfig config;
    private final HostAndPort host;
    private final Authenticator authenticator;
    private final PgConnectionListener listener;

    public StartupOrchestrator(
            WireChannel channel,
            PgConnectionConfig config,
            HostAndPort host,
            Authenticator authenticator,
            PgConnectionListener listener) {
        this.channel = channel;
        this.config = config;
        this.host = host;
        this.authenticator = authenticator;
        this.listener = listener;
    }

    /** Runs the handshake and returns the established session state. */
    public StartupResult run() {
        send(new StartupMessage(config.protocolVersionPolicy().requestedVersionCode(), buildParameters()));

        Map<String, String> parameters = new LinkedHashMap<>();
        BackendKeyData backendKeyData = null;
        int negotiatedVersion = config.protocolVersionPolicy().requestedVersionCode();
        boolean credentialRequested = false;

        // cleanup() zeroes any driver-owned secret the authenticator holds across calls (the SCRAM
        // exchange); the finally guarantees it runs on a failed login too, not only on success.
        try {
            while (true) {
                BackendMessage message = readNext();
                switch (message) {
                    case AuthenticationRequest.Ok ignored -> {
                        // authentication succeeded; enforce require_auth for the trust (no-credential) case
                        if (!credentialRequested) {
                            enforceRequireAuth(AuthMethod.NONE);
                            enforceChannelBinding(AuthMethod.NONE);
                        }
                    }
                    case AuthenticationRequest request -> {
                        AuthMethod method = AuthMethod.of(request);
                        enforceRequireAuth(method);
                        enforceChannelBinding(method);
                        credentialRequested = true;
                        authenticator.handle(request, this);
                    }
                    case ParameterStatus status -> parameters.put(status.name(), status.value());
                    case BackendKeyData keyData -> backendKeyData = keyData;
                    case NegotiateProtocolVersion negotiate -> negotiatedVersion = handleNegotiation(negotiate);
                    case NoticeResponse notice -> listener.onNotice(ServerErrors.toNotice(notice.fields()));
                    case ErrorResponse error -> throw mapStartupError(error);
                    case ReadyForQuery ready -> {
                        return new StartupResult(parameters, backendKeyData, negotiatedVersion, ready.status());
                    }
                    default ->
                        throw new PgConnectionException("unexpected message during startup: "
                                + message.getClass().getSimpleName());
                }
            }
        } finally {
            authenticator.cleanup();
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
        if (!config.protocolVersionPolicy().allowsNegotiationFallback()) {
            throw new PgConnectionException("server does not support the requested protocol version "
                    + "and protocol-version fallback is not enabled");
        }
        return ProtocolConstants.protocolVersion(3, negotiate.newestMinorVersion());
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
        if ("28".equals(serverMessage.sqlStateClass())) {
            return new PgAuthenticationException(serverMessage);
        }
        return new PgConnectionException(serverMessage);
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
    public String host() {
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
    public byte[] channelBindingData() {
        return channel.channelBindingData();
    }

    private BackendMessage readNext() {
        return channel.next();
    }
}
