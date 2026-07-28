package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.postgresql.PgPropertyMappings.Support;
import org.postgresql.client.core.AuthMethod;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.auth.AuthenticationContext;
import org.postgresql.client.core.auth.AuthenticationProvider;
import org.postgresql.plugin.AuthenticationPlugin;
import org.postgresql.plugin.AuthenticationRequestType;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/** Covers loading and adapting {@code authenticationPluginClassName} in the compatibility layer. */
class AuthenticationPluginAdapterTest {

    private static AuthenticationContext context(AuthMethod method) {
        return new AuthenticationContext(method, "app", "db.example.com", 5432, "appdb", true);
    }

    /** A pgjdbc-style plugin: records the request type and returns a fixed secret. */
    public static final class RecordingPlugin implements AuthenticationPlugin {
        static AuthenticationRequestType lastType;

        public RecordingPlugin() {}

        @Override
        public char[] getPassword(AuthenticationRequestType type) {
            lastType = type;
            return "iam-token".toCharArray();
        }
    }

    /** A pgjdbc-style plugin that refuses by throwing, as pgjdbc plugins do. */
    public static final class ThrowingPlugin implements AuthenticationPlugin {
        public ThrowingPlugin() {}

        @Override
        public char[] getPassword(AuthenticationRequestType type) throws PSQLException {
            throw new PSQLException("nope", PSQLState.INVALID_PASSWORD);
        }
    }

    /** A class implementing the native seam directly is used as-is, without adaptation. */
    public static final class NativeProvider implements AuthenticationProvider {
        public NativeProvider() {}

        @Override
        public char[] getPassword(AuthenticationContext ctx) {
            return "native".toCharArray();
        }
    }

    /** Implements neither supported interface. */
    public static final class NotAPlugin {
        public NotAPlugin() {}
    }

    /** Flipped only if {@link Gadget}'s static initializer or constructor ever runs. */
    static final AtomicBoolean GADGET_RAN = new AtomicBoolean(false);

    /**
     * A class implementing neither seam whose static initializer and constructor both flip
     * {@link #GADGET_RAN}. The loader must reject it on the type check before either runs.
     */
    public static final class Gadget {
        static {
            GADGET_RAN.set(true);
        }

        public Gadget() {
            GADGET_RAN.set(true);
        }
    }

    @Test
    void adaptsPgjdbcPluginAndReturnsItsSecret() throws SQLException {
        AuthenticationProvider provider = AuthenticationPlugins.load(RecordingPlugin.class.getName());
        assertArrayEquals("iam-token".toCharArray(), provider.getPassword(context(AuthMethod.CLEARTEXT)));
    }

    @Test
    void mapsMechanismToPgjdbcRequestType() throws SQLException {
        AuthenticationProvider provider = AuthenticationPlugins.load(RecordingPlugin.class.getName());

        provider.getPassword(context(AuthMethod.CLEARTEXT));
        assertEquals(AuthenticationRequestType.CLEARTEXT_PASSWORD, RecordingPlugin.lastType);
        provider.getPassword(context(AuthMethod.MD5));
        assertEquals(AuthenticationRequestType.MD5_PASSWORD, RecordingPlugin.lastType);
        provider.getPassword(context(AuthMethod.SCRAM));
        assertEquals(AuthenticationRequestType.SASL, RecordingPlugin.lastType);
    }

    @Test
    void pluginExceptionBecomesAuthenticationFailure() throws SQLException {
        AuthenticationProvider provider = AuthenticationPlugins.load(ThrowingPlugin.class.getName());
        assertThrows(PgAuthenticationException.class, () -> provider.getPassword(context(AuthMethod.CLEARTEXT)));
    }

    @Test
    void nativeProviderIsUsedDirectly() throws SQLException {
        AuthenticationProvider provider = AuthenticationPlugins.load(NativeProvider.class.getName());
        assertArrayEquals("native".toCharArray(), provider.getPassword(context(AuthMethod.CLEARTEXT)));
    }

    @Test
    void blankClassNameLoadsNothing() throws SQLException {
        assertNull(AuthenticationPlugins.load(null));
        assertNull(AuthenticationPlugins.load("  "));
    }

    @Test
    void unknownClassFailsClearly() {
        SQLException e = assertThrows(SQLException.class, () -> AuthenticationPlugins.load("com.example.Nope"));
        assertTrue(e.getMessage().contains("not found"), e.getMessage());
    }

    @Test
    void classImplementingNeitherInterfaceIsRejected() {
        SQLException e = assertThrows(SQLException.class, () -> AuthenticationPlugins.load(NotAPlugin.class.getName()));
        assertTrue(e.getMessage().contains("implements neither"), e.getMessage());
    }

    @Test
    void nonPluginClassIsNotInstantiated() {
        GADGET_RAN.set(false);
        SQLException e = assertThrows(SQLException.class, () -> AuthenticationPlugins.load(Gadget.class.getName()));
        assertTrue(e.getMessage().contains("implements neither"), e.getMessage());
        assertFalse(GADGET_RAN.get(), "the gadget's static initializer/constructor must not run");
    }

    @Test
    void propertyIsEmulatedAndNotForwardedToCore() throws Exception {
        assertEquals(
                Support.EMULATED,
                PgPropertyMappings.get("authenticationPluginClassName").support());

        Properties info = new Properties();
        info.setProperty("user", "bob");
        info.setProperty("authenticationPluginClassName", RecordingPlugin.class.getName());
        Properties core = Driver.translateProperties(info);
        assertNull(core.getProperty("authenticationPluginClassName"));
    }
}
