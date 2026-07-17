package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Installs the pgjdbc vendor-extension ring on a pg-java connection (N4.3). {@link #wrap(Connection)}
 * returns a dynamic proxy that is both a {@link Connection} and an {@link PGConnection}: ordinary
 * JDBC calls forward to the native connection unchanged, while the pgjdbc vendor methods are served
 * by a {@link PgConnectionImpl} over the same connection. Because the proxy implements
 * {@link PGConnection}, ported pgjdbc code that casts to it, or calls
 * {@code connection.unwrap(PGConnection.class)}, works.
 *
 * <p>This mirrors the logical-handle proxy the native driver already uses for pooled connections,
 * rather than hand-delegating the full {@link Connection} surface.
 */
final class PgConnections {

    private PgConnections() {}

    /** Wraps {@code delegate} with pgjdbc's default vendor settings. */
    static Connection wrap(Connection delegate) {
        return wrap(delegate, VendorSettings.defaults());
    }

    /** Wraps {@code delegate} so it also answers the pgjdbc {@link PGConnection} vendor API. */
    static Connection wrap(Connection delegate, VendorSettings settings) {
        // Map the built-in types onto their org.postgresql.* shapes (interval, geometric, ...) before
        // any query runs, so getObject/binding match pgjdbc (N4.3).
        org.postgresql.internal.CompatTypes.install(delegate);
        return (Connection) Proxy.newProxyInstance(
                PgConnections.class.getClassLoader(),
                new Class<?>[] {
                    Connection.class,
                    PGConnection.class,
                    org.postgresql.jdbc.PgConnection.class,
                    org.postgresql.core.BaseConnection.class
                },
                new Handler(delegate, settings));
    }

    /** Routes each proxied call to the vendor view, the wrapper contract, or the native connection. */
    private static final class Handler implements InvocationHandler {

        private final Connection delegate;
        private final VendorSettings settings;
        private final PgConnectionImpl api;

        Handler(Connection delegate, VendorSettings settings) {
            this.delegate = delegate;
            this.settings = settings;
            this.api = new PgConnectionImpl(delegate, settings);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            // Vendor methods (including PGConnection.createArrayOf(String, Object)) go to the view;
            // the native createArrayOf(String, Object[]) is declared on Connection and falls through.
            if (method.getDeclaringClass() == PGConnection.class) {
                return invokeOn(api, method, args);
            }
            switch (method.getName()) {
                case "createStatement", "prepareStatement", "prepareCall" -> {
                    // Statements get the pgjdbc vendor ring too (org.postgresql.PGStatement), and
                    // inherit the connection-level defaults, mirroring pgjdbc.
                    Statement statement = (Statement) invokeOn(delegate, method, args);
                    Statement wrapped = PgStatements.wrap(statement, (Connection) proxy, settings.prepareThreshold);
                    if (settings.defaultFetchSize > 0) {
                        wrapped.setFetchSize(settings.defaultFetchSize);
                    }
                    return wrapped;
                }
                case "unwrap" -> {
                    Class<?> iface = (Class<?>) args[0];
                    return iface.isInstance(proxy) ? proxy : delegate.unwrap(iface);
                }
                case "isWrapperFor" -> {
                    Class<?> iface = (Class<?>) args[0];
                    return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                case "toString" -> {
                    return "PgCompatConnection[" + delegate + "]";
                }
                case "getTransactionState" -> {
                    // org.postgresql.core.BaseConnection vendor method served over the same core connection.
                    return api.getTransactionState();
                }
                default -> {
                    return invokeOn(delegate, method, args);
                }
            }
        }

        /** Invokes {@code method} on {@code target}, unwrapping the reflective exception wrapper. */
        private static Object invokeOn(Object target, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
