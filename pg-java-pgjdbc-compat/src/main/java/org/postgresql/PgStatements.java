package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;

/**
 * Installs the pgjdbc {@link PGStatement} vendor ring on a native statement, mirroring what
 * {@link PgConnections} does for connections: the returned proxy implements the statement's JDBC
 * interface plus {@link PGStatement}, so ported pgjdbc code that casts to it, or calls
 * {@code statement.unwrap(PGStatement.class)}, works.
 *
 * <p>The vendor state (prepare threshold, use-server-prepare) is held per wrapper for source and
 * read-back compatibility; the pg-java driver's actual preparation is governed by the connection's
 * prepared-statement cache (see {@link PGStatement}).
 */
final class PgStatements {

    /** pgjdbc's default prepare threshold. */
    static final int DEFAULT_PREPARE_THRESHOLD = 5;

    private PgStatements() {}

    /**
     * Wraps {@code delegate} so it also answers the pgjdbc {@link PGStatement} vendor API.
     * {@code connectionProxy} is returned from {@code getConnection()} so statement callers land
     * back on the vendor-wrapped connection.
     */
    static Statement wrap(Statement delegate, Connection connectionProxy, int prepareThreshold) {
        Class<?> jdbcInterface = Statement.class;
        if (delegate instanceof CallableStatement) {
            jdbcInterface = CallableStatement.class;
        } else if (delegate instanceof PreparedStatement) {
            jdbcInterface = PreparedStatement.class;
        }
        return (Statement) Proxy.newProxyInstance(
                PgStatements.class.getClassLoader(),
                new Class<?>[] {jdbcInterface, PGStatement.class},
                new Handler(delegate, connectionProxy, prepareThreshold));
    }

    /** Routes each proxied call to the vendor state, the wrapper contract, or the native statement. */
    private static final class Handler implements InvocationHandler {

        private final Statement delegate;
        private final Connection connectionProxy;
        private int prepareThreshold;

        Handler(Statement delegate, Connection connectionProxy, int prepareThreshold) {
            this.delegate = delegate;
            this.connectionProxy = connectionProxy;
            this.prepareThreshold = prepareThreshold;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == PGStatement.class) {
                return switch (method.getName()) {
                    case "getLastOID" -> 0L;
                    case "setUseServerPrepare" -> {
                        prepareThreshold = (Boolean) args[0] ? 1 : 0;
                        yield null;
                    }
                    case "isUseServerPrepare" -> prepareThreshold != 0;
                    case "setPrepareThreshold" -> {
                        // pgjdbc semantics: a negative threshold means server-prepare from the
                        // first execution; it is stored (and read back) as 1.
                        int requested = (Integer) args[0];
                        prepareThreshold = requested < 0 ? 1 : requested;
                        yield null;
                    }
                    case "getPrepareThreshold" -> prepareThreshold;
                    case "getAdaptiveFetch" -> false;
                    default ->
                        throw new UnsupportedOperationException("org.postgresql.PGStatement." + method.getName()
                                + " is not supported by the pg-java pgjdbc compat driver");
                };
            }
            switch (method.getName()) {
                case "unwrap" -> {
                    Class<?> iface = (Class<?>) args[0];
                    return iface.isInstance(proxy) ? proxy : delegate.unwrap(iface);
                }
                case "isWrapperFor" -> {
                    Class<?> iface = (Class<?>) args[0];
                    return iface.isInstance(proxy) || delegate.isWrapperFor(iface);
                }
                case "getConnection" -> {
                    return connectionProxy;
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                case "toString" -> {
                    return "PgCompatStatement[" + delegate + "]";
                }
                default -> {
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            }
        }
    }
}
