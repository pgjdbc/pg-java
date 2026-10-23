package org.postgresql.client.compat.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reaches the compat {@link org.postgresql.Driver}'s package-private behavior from the data sources,
 * which live in other packages: its pgjdbc-to-native property translation, and the steps it applies
 * to every new connection (the emulated {@code readOnly} and the vendor-extension ring). The
 * behavior stays package-private in {@code org.postgresql}, an exported pgjdbc-named package, and
 * the driver installs it here when its class initializes; this package is not exported.
 */
public final class CompatDriverHooks {

    /** The driver's own implementations. */
    public interface Hooks {
        /** Translates pgjdbc property names and values to the native driver's. */
        Properties translate(Properties pgjdbcProperties) throws SQLException;

        /** Applies what {@code Driver.connect} does to a native connection, given the pgjdbc bag. */
        Connection finishConnection(Connection nativeConnection, Properties pgjdbcProperties) throws SQLException;
    }

    private static final AtomicReference<Hooks> HOOKS = new AtomicReference<>();

    private CompatDriverHooks() {}

    /** Called once by the driver's static initializer; later calls are ignored. */
    public static void install(Hooks hooks) {
        HOOKS.compareAndSet(null, hooks);
    }

    /** Translates {@code pgjdbcProperties} the way {@code Driver.connect} translates its own. */
    public static Properties translate(Properties pgjdbcProperties) throws SQLException {
        return hooks().translate(pgjdbcProperties);
    }

    /** Finishes {@code nativeConnection} the way {@code Driver.connect} finishes its own. */
    public static Connection finishConnection(Connection nativeConnection, Properties pgjdbcProperties)
            throws SQLException {
        return hooks().finishConnection(nativeConnection, pgjdbcProperties);
    }

    private static Hooks hooks() {
        Hooks installed = HOOKS.get();
        if (installed == null) {
            org.postgresql.Driver.isRegistered(); // initializes the driver class, which installs them
            installed = HOOKS.get();
        }
        if (installed == null) {
            throw new IllegalStateException("the compat driver did not install its hooks");
        }
        return installed;
    }
}
