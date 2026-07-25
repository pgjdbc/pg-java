package org.postgresql;

import java.sql.SQLException;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.auth.AuthenticationContext;
import org.postgresql.client.core.auth.AuthenticationProvider;
import org.postgresql.plugin.AuthenticationPlugin;
import org.postgresql.plugin.AuthenticationRequestType;
import org.postgresql.util.PSQLException;

/**
 * Loads the {@code authenticationPluginClassName} for the compatibility driver and adapts it to the
 * core {@link AuthenticationProvider} seam. A named class may implement either the native
 * {@link AuthenticationProvider} or a pgjdbc {@link AuthenticationPlugin}; the latter is wrapped so
 * the core handshake can drive it, translating the mechanism into pgjdbc's
 * {@link AuthenticationRequestType} and surfacing a thrown {@link PSQLException} as an
 * authentication failure.
 */
final class AuthenticationPlugins {

    private AuthenticationPlugins() {}

    /**
     * Instantiates {@code className} (public no-arg constructor) and adapts it to an
     * {@link AuthenticationProvider}, or returns {@code null} when no class is configured.
     */
    static AuthenticationProvider load(String className) throws SQLException {
        if (className == null || className.isBlank()) {
            return null;
        }
        String name = className.trim();
        try {
            // Resolve without initializing and confirm the type BEFORE the class initializer or
            // constructor runs (N2.9), so a class name that implements neither seam cannot execute
            // code merely by being named here.
            Class<?> clazz = Class.forName(name, false, AuthenticationPlugins.class.getClassLoader());
            boolean isProvider = AuthenticationProvider.class.isAssignableFrom(clazz);
            boolean isPlugin = AuthenticationPlugin.class.isAssignableFrom(clazz);
            if (!isProvider && !isPlugin) {
                throw new SQLException("authentication plugin class " + name + " implements neither "
                        + AuthenticationProvider.class.getName() + " nor " + AuthenticationPlugin.class.getName());
            }
            Object instance = clazz.getDeclaredConstructor().newInstance();
            return isProvider ? (AuthenticationProvider) instance : adapt((AuthenticationPlugin) instance);
        } catch (ClassNotFoundException e) {
            throw new SQLException("authentication plugin class not found: " + name, e);
        } catch (NoSuchMethodException e) {
            throw new SQLException("authentication plugin class " + name + " has no public no-arg constructor", e);
        } catch (ReflectiveOperationException e) {
            throw new SQLException("failed to instantiate authentication plugin class " + name, e);
        }
    }

    /** Wraps a pgjdbc {@link AuthenticationPlugin} as a core {@link AuthenticationProvider}. */
    private static AuthenticationProvider adapt(AuthenticationPlugin plugin) {
        return (AuthenticationContext context) -> {
            try {
                return plugin.getPassword(requestType(context.method()));
            } catch (PSQLException e) {
                throw new PgAuthenticationException("authentication plugin failed to supply a password", e);
            }
        };
    }

    /** Maps a core mechanism to the pgjdbc request type a plugin expects. */
    private static AuthenticationRequestType requestType(AuthMethod method) {
        return switch (method) {
            case CLEARTEXT -> AuthenticationRequestType.CLEARTEXT_PASSWORD;
            case MD5 -> AuthenticationRequestType.MD5_PASSWORD;
            case SCRAM -> AuthenticationRequestType.SASL;
            case GSS -> AuthenticationRequestType.GSS;
            case SSPI -> AuthenticationRequestType.SSPI;
            case NONE, OTHER ->
                throw new PgAuthenticationException(
                        "authentication plugin cannot supply a credential for method " + method.token());
        };
    }
}
