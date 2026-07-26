package org.postgresql.client.core.internal;

import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Capabilities;
import org.postgresql.client.core.ServerVersion;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.TransactionStatus;

/**
 * The outcome of a successful startup handshake: the run-time parameters reported by the
 * server, the cancellation key, the protocol version actually negotiated, and the
 * transaction status from the first {@code ReadyForQuery}.
 *
 * @param parameters server {@code ParameterStatus} values accumulated during startup
 * @param backendKeyData the cancellation key, or {@code null} if the server sent none
 * @param negotiatedProtocolVersion the protocol version in effect after any negotiation
 * @param transactionStatus the status from the first {@code ReadyForQuery}
 */
public record StartupResult(
        Map<String, String> parameters,
        @Nullable BackendKeyData backendKeyData,
        int negotiatedProtocolVersion,
        TransactionStatus transactionStatus) {

    public StartupResult {
        parameters = Map.copyOf(parameters);
    }

    /** Derives the server's capabilities from the reported version and negotiated protocol. */
    public Capabilities capabilities() {
        return new Capabilities(serverVersion(), negotiatedProtocolVersion);
    }

    /** The server version from {@code server_version_num} (preferred) or {@code server_version}. */
    public ServerVersion serverVersion() {
        String num = parameters.get("server_version_num");
        if (num != null) {
            try {
                return ServerVersion.fromVersionNum(Integer.parseInt(num.trim()));
            } catch (NumberFormatException ignored) {
                // fall through to the string form
            }
        }
        String version = parameters.get("server_version");
        return version != null ? ServerVersion.parse(version) : new ServerVersion(0, 0);
    }

    public Optional<String> parameter(String name) {
        return Optional.ofNullable(parameters.get(name));
    }
}
