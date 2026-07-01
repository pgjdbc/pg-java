package org.postgresql;

import com.jackdb.pgjava.core.AuthMethod;
import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.auth.AuthenticationContext;
import com.jackdb.pgjava.core.auth.AuthenticationProvider;
import java.sql.SQLException;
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
        Object instance;
        try {
            instance = Class.forName(name).getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new SQLException("authentication plugin class not found: " + name, e);
        } catch (NoSuchMethodException e) {
            throw new SQLException("authentication plugin class " + name + " has no public no-arg constructor", e);
        } catch (ReflectiveOperationException e) {
            throw new SQLException("failed to instantiate authentication plugin class " + name, e);
        }
        if (instance instanceof AuthenticationProvider provider) {
            return provider;
        }
        if (instance instanceof AuthenticationPlugin plugin) {
            return adapt(plugin);
        }
        throw new SQLException("authentication plugin class " + name + " implements neither "
                + AuthenticationProvider.class.getName() + " nor " + AuthenticationPlugin.class.getName());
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
