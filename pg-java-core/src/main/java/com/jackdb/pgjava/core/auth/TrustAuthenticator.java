package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.FrontendMessage;
import java.util.function.Consumer;

/**
 * An authenticator for trust authentication only: the server is expected to send
 * {@code AuthenticationOk} immediately. Any request for credentials (cleartext, MD5,
 * SASL, or an unsupported mechanism) fails with a clear error. Password and SCRAM
 * authenticators arrive in Phase 8.
 */
public final class TrustAuthenticator implements Authenticator {

    public static final TrustAuthenticator INSTANCE = new TrustAuthenticator();

    @Override
    public void handle(AuthenticationRequest request, Consumer<FrontendMessage> send) {
        throw new PgAuthenticationException("server requested authentication ("
                + request.getClass().getSimpleName() + ") but only trust authentication is configured");
    }
}
