package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.protocol.message.AuthenticationRequest;

/**
 * Handles the authentication exchange. The startup orchestration calls {@link #handle} for
 * each non-{@code Ok} {@code Authentication} request the server sends; the authenticator
 * writes any response message(s) via the {@link AuthExchange} and may keep state across
 * calls (for the multi-round-trip SCRAM exchange).
 *
 * <p>An {@code AuthenticationOk} is handled by the orchestration itself and never reaches an
 * authenticator.
 */
public interface Authenticator {

    void handle(AuthenticationRequest request, AuthExchange exchange);
}
