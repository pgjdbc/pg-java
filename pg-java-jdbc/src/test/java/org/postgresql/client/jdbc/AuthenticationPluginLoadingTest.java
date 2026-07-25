package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.AuthenticationContext;
import org.postgresql.client.core.auth.AuthenticationProvider;

/** Covers the JDBC driver loading an {@code authenticationPluginClassName} into a provider. */
class AuthenticationPluginLoadingTest {

    private static final String PROPERTY = "authenticationPluginClassName";

    private final PgDriver driver = new PgDriver();

    /** A well-formed provider: public, public no-arg constructor. */
    public static final class GoodProvider implements AuthenticationProvider {
        public GoodProvider() {}

        @Override
        public char[] getPassword(AuthenticationContext context) {
            return "token".toCharArray();
        }
    }

    /** Does not implement {@link AuthenticationProvider}. */
    public static final class NotAProvider {
        public NotAProvider() {}
    }

    /** Flipped only if {@link Gadget}'s static initializer or constructor ever runs. */
    static final AtomicBoolean GADGET_RAN = new AtomicBoolean(false);

    /**
     * A non-provider class whose static initializer and constructor both flip {@link #GADGET_RAN}.
     * The loader must reject it on the type check <em>before</em> either runs, so the flag stays
     * false. (Referencing {@code GADGET_RAN} triggers initialization of the outer test class, not of
     * {@code Gadget}, so the assertion itself does not run the gadget.)
     */
    public static final class Gadget {
        static {
            GADGET_RAN.set(true);
        }

        public Gadget() {
            GADGET_RAN.set(true);
        }
    }

    /** Implements the interface but has no usable no-arg constructor. */
    public static final class NoNoArgProvider implements AuthenticationProvider {
        public NoNoArgProvider(String required) {
            // requires an argument
        }

        @Override
        public char[] getPassword(AuthenticationContext context) {
            return new char[0];
        }
    }

    private static Properties pluginProperty(String className) {
        Properties props = new Properties();
        props.setProperty("user", "app"); // a valid config so loading is reached
        props.setProperty(PROPERTY, className);
        return props;
    }

    @Test
    void unknownClassFailsClearly() {
        SQLException e = assertThrows(
                SQLException.class,
                () -> driver.connect("jdbc:postgresql://localhost/db", pluginProperty("com.example.NoSuchProvider")));
        assertTrue(e.getMessage().contains("not found"), e.getMessage());
    }

    @Test
    void classNameFromUrlQueryIsIgnored() {
        // The plugin name must NOT be honored from the URL query (trusted-equivalent-to-code, N2.9).
        // A name supplied only in the URL is neither loaded nor forwarded to core, so the attempt
        // fails as an ordinary connection error, not a plugin-loading error.
        SQLException e = assertThrows(
                SQLException.class,
                () -> driver.connect(
                        "jdbc:postgresql://127.0.0.1:1/db?connect_timeout=1&user=app&" + PROPERTY
                                + "=com.example.NoSuchProvider",
                        new Properties()));
        assertFalse(e.getMessage().contains("not found"), e.getMessage());
        assertFalse(e.getMessage().contains("authentication plugin"), e.getMessage());
    }

    @Test
    void classNotImplementingTheInterfaceIsRejected() {
        SQLException e = assertThrows(
                SQLException.class,
                () -> driver.connect("jdbc:postgresql://localhost/db", pluginProperty(NotAProvider.class.getName())));
        assertTrue(e.getMessage().contains("does not implement"), e.getMessage());
    }

    @Test
    void nonProviderClassIsNotInstantiated() {
        GADGET_RAN.set(false);
        SQLException e = assertThrows(
                SQLException.class,
                () -> driver.connect("jdbc:postgresql://localhost/db", pluginProperty(Gadget.class.getName())));
        assertTrue(e.getMessage().contains("does not implement"), e.getMessage());
        assertFalse(GADGET_RAN.get(), "the gadget's static initializer/constructor must not run");
    }

    @Test
    void classWithoutNoArgConstructorIsRejected() {
        SQLException e = assertThrows(
                SQLException.class,
                () -> driver.connect(
                        "jdbc:postgresql://localhost/db", pluginProperty(NoNoArgProvider.class.getName())));
        assertTrue(e.getMessage().contains("no-arg constructor"), e.getMessage());
    }

    @Test
    void validProviderPassesTheLoaderThenIsUsedToConnect() {
        // Port 1 on loopback refuses immediately, so the attempt fails AFTER the loader accepts the
        // class. The failure must therefore be a connection error, not a plugin-loading error.
        SQLException e = assertThrows(
                SQLException.class,
                () -> driver.connect(
                        "jdbc:postgresql://127.0.0.1:1/db?connect_timeout=1",
                        pluginProperty(GoodProvider.class.getName())));
        assertFalse(e.getMessage().contains("authentication plugin class"), e.getMessage());
    }

    @Test
    void propertyInfoAdvertisesThePlugin() {
        DriverPropertyInfo[] info = driver.getPropertyInfo("jdbc:postgresql://localhost/db", new Properties());
        assertTrue(Arrays.stream(info).anyMatch(p -> p.name.equals(PROPERTY)));
    }
}
