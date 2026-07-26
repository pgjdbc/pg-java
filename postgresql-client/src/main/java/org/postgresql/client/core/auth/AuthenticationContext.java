package org.postgresql.client.core.auth;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.Experimental;

/**
 * The per-connection context handed to an {@link AuthenticationProvider} when the server requests a
 * credential: the authentication {@link #method() mechanism} the server chose, plus the target the
 * driver is authenticating against.
 *
 * <p>Credential schemes such as AWS RDS IAM sign a token for a specific host, port, and user, so
 * {@link #host()}/{@link #port()} are the host actually being connected to for this attempt, which
 * varies across multi-host failover.
 *
 * @param method the authentication mechanism the server requested
 * @param user the database user from the connection configuration
 * @param host the host being connected to (a hostname, or a directory path for a Unix-domain
 *     socket)
 * @param port the TCP port being connected to
 * @param database the target database name
 * @param isTls whether the connection is running over TLS
 */
@Experimental
public record AuthenticationContext(
        AuthMethod method, String user, @Nullable String host, int port, String database, boolean isTls) {}
