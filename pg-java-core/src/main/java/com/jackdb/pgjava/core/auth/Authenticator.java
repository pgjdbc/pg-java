package com.jackdb.pgjava.core.auth;

import com.jackdb.pgjava.protocol.message.AuthenticationRequest;
import com.jackdb.pgjava.protocol.message.FrontendMessage;
import java.util.function.Consumer;

/**
 * Handles the authentication exchange. The startup orchestration calls
 * {@link #handle} for each non-{@code Ok} {@code Authentication} request the server
 * sends; the authenticator writes any response message(s) via {@code send} and may keep
 * state across calls (for the multi-round-trip SCRAM exchange, Phase 8).
 *
 * <p>An {@code AuthenticationOk} is handled by the orchestration itself and never
 * reaches an authenticator.
 */
public interface Authenticator {

    void handle(AuthenticationRequest request, Consumer<FrontendMessage> send);
}
