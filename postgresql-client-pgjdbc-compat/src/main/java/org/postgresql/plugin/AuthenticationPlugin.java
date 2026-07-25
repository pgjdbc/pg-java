package org.postgresql.plugin;

import org.postgresql.util.PSQLException;

/**
 * Supplies the password for an authentication exchange, resolved at connect time. Mirrors pgjdbc's
 * {@code org.postgresql.plugin.AuthenticationPlugin} so an existing pgjdbc plugin (for example an
 * AWS RDS IAM token provider) is a drop-in: name it with the {@code authenticationPluginClassName}
 * connection property and the compatibility layer adapts it to the pg-java credential seam.
 */
public interface AuthenticationPlugin {

    /**
     * Returns the password for the given mechanism as a fresh {@code char[]} (the driver takes
     * ownership and zeroes it after use). Throw to reject the mechanism.
     */
    char[] getPassword(AuthenticationRequestType type) throws PSQLException;
}
