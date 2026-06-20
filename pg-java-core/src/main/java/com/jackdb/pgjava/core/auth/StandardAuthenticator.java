package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.Secret;
import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.PasswordMessage;
import java.util.Arrays;

/**
 * The credential-handling authenticator used for non-trust connections. A fresh instance is
 * created per connection because the SCRAM exchange is stateful across calls.
 *
 * <p>Dispatches on the server's {@code Authentication} request: cleartext password here, with
 * MD5 and SCRAM (incl. channel binding) layered on in later commits. Secrets are encoded into
 * short-lived buffers that are zeroed immediately after the response is sent (ADR-0010); the
 * caller-owned {@link Secret} in the configuration is left intact.
 */
public final class StandardAuthenticator implements Authenticator {

    @Override
    public void handle(AuthenticationRequest request, AuthExchange exchange) {
        switch (request) {
            case AuthenticationRequest.CleartextPassword ignored -> cleartextPassword(exchange);
            default -> throw new PgAuthenticationException(
                    "unsupported or unexpected authentication request: " + request.getClass().getSimpleName());
        }
    }

    /** Sends the password in clear (it should only be used over TLS; see the require_auth policy). */
    private void cleartextPassword(AuthExchange exchange) {
        Secret password = requirePassword(exchange);
        byte[] bytes = password.toUtf8Bytes();
        try {
            exchange.send(new PasswordMessage(bytes));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static Secret requirePassword(AuthExchange exchange) {
        Secret password = exchange.config().password();
        if (password == null) {
            throw new PgAuthenticationException("server requested a password but none was configured");
        }
        return password;
    }
}
