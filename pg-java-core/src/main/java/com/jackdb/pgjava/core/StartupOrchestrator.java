package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.auth.Authenticator;
import com.jackdb.pgjava.core.transport.Transport;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.ProtocolDecoder;
import com.jackdb.pgjava.protocol.ProtocolEncoder;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.BackendKeyData;
import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.FrontendMessage;
import com.jackdb.pgjava.protocol.message.NegotiateProtocolVersion;
import com.jackdb.pgjava.protocol.message.NoticeResponse;
import com.jackdb.pgjava.protocol.message.ParameterStatus;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import com.jackdb.pgjava.protocol.message.StartupMessage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
public final class StartupOrchestrator {

    private final Transport transport;
    private final PgConnectionConfig config;
    private final Authenticator authenticator;
    private final PgConnectionListener listener;
    private final ProtocolDecoder decoder;
    private final byte[] readBuffer = new byte[8192];

    public StartupOrchestrator(
            Transport transport,
            PgConnectionConfig config,
            Authenticator authenticator,
            PgConnectionListener listener) {
        this.transport = transport;
        this.config = config;
        this.authenticator = authenticator;
        this.listener = listener;
        this.decoder = config.sizeLimits().newDecoder();
    }

    /** Runs the handshake and returns the established session state. */
    public StartupResult run() {
        send(new StartupMessage(config.protocolVersionPolicy().requestedVersionCode(), buildParameters()));

        Map<String, String> parameters = new LinkedHashMap<>();
        BackendKeyData backendKeyData = null;
        int negotiatedVersion = config.protocolVersionPolicy().requestedVersionCode();

        while (true) {
            BackendMessage message = readNext();
            switch (message) {
                case AuthenticationRequest.Ok ignored -> {
                    // authentication succeeded; keep reading session parameters
                }
                case AuthenticationRequest request -> authenticator.handle(request, this::send);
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

    private PgException mapStartupError(ErrorResponse error) {
        PgServerMessage serverMessage = ServerErrors.toServerMessage(error.fields());
        if ("28".equals(serverMessage.sqlStateClass())) {
            return new PgAuthenticationException(serverMessage);
        }
        return new PgConnectionException(serverMessage);
    }

    private void send(FrontendMessage message) {
        ProtocolEncoder encoder = new ProtocolEncoder();
        encoder.write(message);
        transport.write(encoder.toByteArray());
        transport.flush();
    }

    private BackendMessage readNext() {
        BackendMessage message = decoder.next();
        while (message == null) {
            int n = transport.read(readBuffer, 0, readBuffer.length);
            if (n < 0) {
                throw new PgConnectionException("server closed the connection during startup");
            }
            decoder.feed(readBuffer, 0, n);
            message = decoder.next();
        }
        return message;
    }
}
