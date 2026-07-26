package org.postgresql.client.core.auth;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.protocol.message.FrontendMessage;

/**
 * The context an {@link Authenticator} acts within during the startup handshake: it writes
 * response messages back to the server and exposes the connection configuration and the TLS
 * state needed for password, MD5, and SCRAM (incl. channel binding) authentication.
 *
 * <p>Provided by the startup orchestration, which is backed by the live connection. An
 * authenticator must not retain it past the handshake.
 */
@Experimental
public interface AuthExchange {

    /** Sends a frontend message (a PasswordMessage or SASL message) to the server. */
    void send(FrontendMessage message);

    /** The connection configuration, source of the user, password, and auth policies. */
    PgConnectionConfig config();

    /**
     * The host being connected to for this attempt (a hostname, or a directory path for a
     * Unix-domain socket). Exposed because credential schemes such as AWS RDS IAM sign a secret for
     * a specific host, which varies across multi-host failover.
     */
    @Nullable
    String host();

    /** The TCP port being connected to for this attempt. */
    int port();

    /** Whether the connection is running over TLS (required for channel binding). */
    boolean isTls();

    /**
     * The {@code tls-server-end-point} channel-binding value (RFC 5929) for this connection,
     * or {@code null} when not over TLS or when the peer presented no certificate.
     */
    byte @Nullable [] channelBindingData();
}
