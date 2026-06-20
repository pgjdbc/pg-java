package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.protocol.message.FrontendMessage;

/**
 * The context an {@link Authenticator} acts within during the startup handshake: it writes
 * response messages back to the server and exposes the connection configuration and the TLS
 * state needed for password, MD5, and SCRAM (incl. channel binding) authentication.
 *
 * <p>Provided by the startup orchestration, which is backed by the live connection. An
 * authenticator must not retain it past the handshake.
 */
public interface AuthExchange {

    /** Sends a frontend message (a PasswordMessage or SASL message) to the server. */
    void send(FrontendMessage message);

    /** The connection configuration, source of the user, password, and auth policies. */
    PgConnectionConfig config();

    /** Whether the connection is running over TLS (required for channel binding). */
    boolean isTls();

    /**
     * The {@code tls-server-end-point} channel-binding value (RFC 5929) for this connection,
     * or {@code null} when not over TLS or when the peer presented no certificate.
     */
    byte[] channelBindingData();
}
