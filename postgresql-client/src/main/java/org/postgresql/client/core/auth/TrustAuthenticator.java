package org.postgresql.client.core.auth;

import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.protocol.message.AuthenticationRequest;

/**
 * An authenticator for trust authentication only: the server is expected to send
 * {@code AuthenticationOk} immediately. Any request for credentials (cleartext, MD5, SASL,
 * or an unsupported mechanism) fails with a clear error. The credential-handling
 * authenticator is {@link StandardAuthenticator}.
 */
@Experimental
public final class TrustAuthenticator implements Authenticator {

    /** Not instantiable: use the INSTANCE singleton. */
    private TrustAuthenticator() {}

    public static final TrustAuthenticator INSTANCE = new TrustAuthenticator();

    @Override
    public void handle(AuthenticationRequest request, AuthExchange exchange) {
        throw new PgAuthenticationException("server requested authentication ("
                + request.getClass().getSimpleName() + ") but only trust authentication is configured");
    }
}
