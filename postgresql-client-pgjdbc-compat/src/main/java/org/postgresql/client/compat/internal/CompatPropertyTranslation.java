package org.postgresql.client.compat.internal;

import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reaches the compat {@link org.postgresql.Driver}'s pgjdbc-to-native property translation from the
 * data sources, which live in other packages. The translation stays package-private in
 * {@code org.postgresql}, an exported pgjdbc-named package, and the driver installs it here when
 * its class initializes; this package is not exported.
 */
public final class CompatPropertyTranslation {

    /** Translates pgjdbc property names and values to the native driver's. */
    @FunctionalInterface
    public interface Translator {
        Properties translate(Properties pgjdbcProperties) throws SQLException;
    }

    private static final AtomicReference<Translator> TRANSLATOR = new AtomicReference<>();

    private CompatPropertyTranslation() {}

    /** Called once by the driver's static initializer; later calls are ignored. */
    public static void install(Translator translator) {
        TRANSLATOR.compareAndSet(null, translator);
    }

    /** Translates {@code pgjdbcProperties} the way {@code Driver.connect} translates its own. */
    public static Properties translate(Properties pgjdbcProperties) throws SQLException {
        Translator translator = TRANSLATOR.get();
        if (translator == null) {
            org.postgresql.Driver.isRegistered(); // initializes the driver class, which installs it
            translator = TRANSLATOR.get();
        }
        if (translator == null) {
            throw new IllegalStateException("the compat driver did not install its property translation");
        }
        return translator.translate(pgjdbcProperties);
    }
}
