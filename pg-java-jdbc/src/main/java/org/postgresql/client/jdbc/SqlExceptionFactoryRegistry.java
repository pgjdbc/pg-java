package org.postgresql.client.jdbc;

import java.util.Objects;

/**
 * Process-wide registry for the optional {@link SqlExceptionFactory} (H3, N4.1). When a factory is
 * installed, the JDBC boundary routes every core server error through it; otherwise the driver's
 * default {@code java.sql} SQLSTATE mapping applies.
 *
 * <p>The factory is a single {@code volatile} global rather than a per-connection setting on purpose:
 * the only intended installer is the pgjdbc compatibility driver ({@code org.postgresql.Driver}),
 * whose class-load already deregisters the native driver and takes over the JVM's
 * {@code jdbc:postgresql:} handling. A global therefore suffices and avoids threading a factory
 * through every {@code Connection}/{@code Statement}/{@code ResultSet}. The trade-off is that
 * installing a factory affects the whole JVM; {@link #reset()} exists so tests can restore the
 * default.
 */
public final class SqlExceptionFactoryRegistry {

    private static volatile SqlExceptionFactory factory;

    private SqlExceptionFactoryRegistry() {}

    /** Installs the factory used to convert core server errors to {@link java.sql.SQLException}s. */
    public static void install(SqlExceptionFactory newFactory) {
        factory = Objects.requireNonNull(newFactory, "newFactory");
    }

    /** Removes any installed factory, restoring the default {@code java.sql} mapping. */
    public static void reset() {
        factory = null;
    }

    /** The installed factory, or {@code null} when the default mapping should be used. */
    public static SqlExceptionFactory current() {
        return factory;
    }
}
