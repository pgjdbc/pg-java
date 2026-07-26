package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Installs the pgjdbc vendor-extension ring on a pg-java connection (N4.3). {@link #wrap(Connection)}
 * returns a dynamic proxy that is both a {@link Connection} and an {@link PGConnection}: ordinary
 * JDBC calls forward to the native connection unchanged, while the pgjdbc vendor methods are served
 * by a {@link CompatConnectionView} over the same connection. Because the proxy implements
 * {@link PGConnection}, ported pgjdbc code that casts to it, or calls
 * {@code connection.unwrap(PGConnection.class)}, works.
 *
 * <p>This mirrors the logical-handle proxy the native driver already uses for pooled connections,
 * rather than hand-delegating the full {@link Connection} surface.
 */
final class CompatConnections {

    private CompatConnections() {}

    /** Wraps {@code delegate} with pgjdbc's default vendor settings. */
    static Connection wrap(Connection delegate) {
        return wrap(delegate, VendorSettings.defaults());
    }

    /** Wraps {@code delegate} so it also answers the pgjdbc {@link PGConnection} vendor API. */
    static Connection wrap(Connection delegate, VendorSettings settings) {
        // Map the built-in types onto their org.postgresql.* shapes (interval, geometric, ...) before
        // any query runs, so getObject/binding match pgjdbc (N4.3).
        org.postgresql.client.compat.internal.CompatTypes.install(delegate);
        return (Connection) Proxy.newProxyInstance(
                CompatConnections.class.getClassLoader(),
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
        private final CompatConnectionView api;
        private final org.postgresql.client.compat.internal.HstoreSupport hstore;
        private final org.postgresql.client.compat.internal.CompatTypeInfo typeInfo;
        private final CompatQueryExecutorView queryExecutor;

        Handler(Connection delegate, VendorSettings settings) {
            this.delegate = delegate;
            this.settings = settings;
            this.api = new CompatConnectionView(delegate, settings);
            this.hstore = new org.postgresql.client.compat.internal.HstoreSupport(delegate);
            this.typeInfo = new org.postgresql.client.compat.internal.CompatTypeInfo(delegate);
            this.queryExecutor = new CompatQueryExecutorView(this.api);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            try {
                return invokeInner(proxy, method, args);
            } catch (SQLException e) {
                // Present the exception the way pgjdbc's surface does: plain SQLExceptions retype
                // to PSQLException, and logServerErrorDetail=false strips sensitive message parts.
                throw ServerErrorRedaction.shape(e, !settings.logServerErrorDetail);
            }
        }

        private Object invokeInner(Object proxy, Method method, Object[] args) throws Throwable {
            // Vendor methods (including PGConnection.createArrayOf(String, Object)) go to the view;
            // the native createArrayOf(String, Object[]) is declared on Connection and falls through.
            if (method.getDeclaringClass() == PGConnection.class) {
                return CompatProxies.invokeOn(api, method, args);
            }
            switch (method.getName()) {
                case "createStatement", "prepareStatement", "prepareCall" -> {
                    // Statements get the pgjdbc vendor ring too (org.postgresql.PGStatement), and
                    // inherit the connection-level defaults, mirroring pgjdbc.
                    Statement statement = (Statement) CompatProxies.invokeOn(delegate, method, args);
                    Statement wrapped = CompatStatements.wrap(statement, (Connection) proxy, settings, hstore);
                    if (settings.defaultFetchSize > 0) {
                        wrapped.setFetchSize(settings.defaultFetchSize);
                    }
                    return wrapped;
                }
                case "getTransactionState" -> {
                    // org.postgresql.core.BaseConnection vendor method served over the same core connection.
                    return api.getTransactionState();
                }
                case "isColumnSanitiserDisabled" -> {
                    return api.isColumnSanitiserDisabled();
                }
                case "haveMinimumServerVersion" -> {
                    return args[0] instanceof org.postgresql.core.Version version
                            ? api.haveMinimumServerVersion(version)
                            : api.haveMinimumServerVersion((Integer) args[0]);
                }
                case "getQueryExecutor" -> {
                    return queryExecutor;
                }
                case "getTypeInfo" -> {
                    // The vendor type view, not DatabaseMetaData.getTypeInfo(): that one is declared
                    // on DatabaseMetaData, not Connection, so the names cannot collide here.
                    return typeInfo;
                }
                default -> {
                    Object common = CompatProxies.invokeCommon(proxy, delegate, "PgCompatConnection", method, args);
                    return common != null ? common : CompatProxies.invokeOn(delegate, method, args);
                }
            }
        }
    }
}
