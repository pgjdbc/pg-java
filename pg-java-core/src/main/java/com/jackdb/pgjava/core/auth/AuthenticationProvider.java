package com.jackdb.pgjava.core.auth;

/**
 * Supplies the secret used to authenticate a single connection, resolved at connect time rather
 * than read from a static configured password. This is the indirection behind credential schemes
 * that mint a short-lived secret per connection — for example an AWS RDS IAM authentication token.
 *
 * <p>The driver consults the provider once per connection, the first (and only) time the server
 * requests a credential, passing the {@link AuthenticationContext} for that exchange. An
 * implementation may:
 *
 * <ul>
 *   <li>inspect {@link AuthenticationContext#method()} and throw to reject an authentication
 *       mechanism it will not produce a secret for (mechanism validation); and
 *   <li>compute the secret on demand for the specific {@link AuthenticationContext#host() host}
 *       and {@link AuthenticationContext#user() user} being connected to — which, under multi-host
 *       failover, is not known until the attempt is made.
 * </ul>
 *
 * <p>The returned array is wrapped in a clearable {@link com.jackdb.pgjava.core.Secret} and zeroed
 * by the driver once the exchange that used it completes (ADR-0010); the implementation must not
 * retain it. Returning {@code null} is treated as "no credential available" and fails the handshake.
 *
 * <p>A single provider instance may serve many connections concurrently, so implementations must be
 * thread-safe.
 */
@FunctionalInterface
public interface AuthenticationProvider {

    /**
     * Returns the secret to authenticate the connection described by {@code context}, as a freshly
     * allocated {@code char[]} the driver takes ownership of and zeroes after use. Throw to reject
     * the requested mechanism; return {@code null} when no credential is available.
     */
    char[] getPassword(AuthenticationContext context);
}
