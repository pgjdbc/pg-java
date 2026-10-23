package org.postgresql.client.core.auth;

import org.postgresql.client.core.Experimental;
import org.postgresql.client.protocol.message.AuthenticationRequest;

/**
 * Handles the authentication exchange. The startup orchestration calls {@link #handle} for
 * each non-{@code Ok} {@code Authentication} request the server sends; the authenticator
 * writes any response message(s) via the {@link AuthExchange} and may keep state across
 * calls (for the multi-round-trip SCRAM exchange).
 *
 * <p>An {@code AuthenticationOk} is handled by the orchestration itself and never reaches
 * {@link #handle}; the orchestration calls {@link #authenticationOk} instead.
 */
@Experimental
public interface Authenticator {

    void handle(AuthenticationRequest request, AuthExchange exchange);

    /**
     * Called when the server reports {@code AuthenticationOk}, before the orchestration accepts it.
     * An authenticator that started a multi-step exchange throws here if that exchange has not
     * finished: a SCRAM server that skips {@code AuthenticationSASLFinal} never proves it knows the
     * password, so accepting its {@code Ok} lets anyone in the middle of a TLS session that is not
     * verified (below {@code verify-ca}) complete the login. The default does nothing.
     */
    default void authenticationOk() {}

    /**
     * Releases any driver-owned secret the authenticator holds across calls (the multi-round-trip
     * SCRAM exchange keeps one). The startup orchestration calls this in a {@code finally} around
     * the whole handshake, so the secret is zeroed on <em>every</em> exit -- including a failed
     * authentication, which is the common case and never reaches the SCRAM final message
     * (ADR-0010). Idempotent and safe to call when nothing is held; the default does nothing.
     */
    default void cleanup() {}
}
