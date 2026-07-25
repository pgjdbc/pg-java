package org.postgresql.client.core.auth;

import org.postgresql.client.core.Experimental;

/**
 * Supplies the secret used to authenticate a single connection, resolved at connect time rather
 * than read from a static configured password. This is the indirection behind credential schemes
 * that mint a short-lived secret per connection -- for example an AWS RDS IAM authentication token.
 *
 * <p>The driver consults the provider once per connection, the first (and only) time the server
 * requests a credential, passing the {@link AuthenticationContext} for that exchange. An
 * implementation may:
 *
 * <ul>
 *   <li>inspect {@link AuthenticationContext#method()} and throw to reject an authentication
 *       mechanism it will not produce a secret for (mechanism validation); and
 *   <li>compute the secret on demand for the specific {@link AuthenticationContext#host() host}
 *       and {@link AuthenticationContext#user() user} being connected to -- which, under multi-host
 *       failover, is not known until the attempt is made.
 * </ul>
 *
 * <p>The returned array is wrapped in a clearable {@link org.postgresql.client.core.Secret} and zeroed
 * by the driver once the exchange that used it completes (ADR-0010); the implementation must not
 * retain it. Returning {@code null} is treated as "no credential available" and fails the handshake.
 *
 * <p>A single provider instance may serve many connections concurrently, so implementations must be
 * thread-safe.
 *
 * <p><b>Transport security.</b> A provider that mints a <em>bearer</em> credential -- a token that a
 * server (or an eavesdropper) could replay, such as an AWS RDS IAM token -- should inspect
 * {@link AuthenticationContext#isTls()} and throw when it is {@code false}, rather than hand the
 * token to a plaintext connection. A reusable password sent under a challenge-response mechanism
 * (MD5/SCRAM) is not exposed this way and may proceed. Because the driver loads and runs a provider
 * class with its own privileges, the class name is trusted-equivalent-to-code and must never derive
 * from untrusted input (see the JDBC {@code authenticationPluginClassName} property).
 */
@FunctionalInterface
@Experimental
public interface AuthenticationProvider {

    /**
     * Returns the secret to authenticate the connection described by {@code context}, as a freshly
     * allocated {@code char[]} the driver takes ownership of and zeroes after use. Throw to reject
     * the requested mechanism; return {@code null} when no credential is available.
     */
    char[] getPassword(AuthenticationContext context);
}
