package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import org.postgresql.client.compat.internal.HstoreSupport;
import org.postgresql.util.PGobject;

/**
 * Installs the pgjdbc {@link PGStatement} vendor ring on a native statement, mirroring what
 * {@link CompatConnections} does for connections: the returned proxy implements the statement's JDBC
 * interface plus {@link PGStatement}, so ported pgjdbc code that casts to it, or calls
 * {@code statement.unwrap(PGStatement.class)}, works.
 *
 * <p>The vendor state (prepare threshold, use-server-prepare) is held per wrapper for source and
 * read-back compatibility; the pg-java driver's actual preparation is governed by the connection's
 * prepared-statement cache (see {@link PGStatement}).
 */
final class CompatStatements {

    private CompatStatements() {}

    /**
     * Wraps {@code delegate} so it also answers the pgjdbc {@link PGStatement} vendor API.
     * {@code connectionProxy} is returned from {@code getConnection()} so statement callers land
     * back on the vendor-wrapped connection.
     */
    static Statement wrap(
            Statement delegate, Connection connectionProxy, VendorSettings settings, HstoreSupport hstore) {
        Class<?> jdbcInterface = Statement.class;
        if (delegate instanceof CallableStatement) {
            jdbcInterface = CallableStatement.class;
        } else if (delegate instanceof PreparedStatement) {
            jdbcInterface = PreparedStatement.class;
        }
        return (Statement) Proxy.newProxyInstance(
                CompatStatements.class.getClassLoader(),
                new Class<?>[] {jdbcInterface, PGStatement.class, org.postgresql.jdbc.PgStatement.class},
                new Handler(delegate, connectionProxy, settings, hstore));
    }

    /** Routes each proxied call to the vendor state, the wrapper contract, or the native statement. */
    private static final class Handler implements InvocationHandler {

        private final Statement delegate;
        private final Connection connectionProxy;
        private final VendorSettings settings;
        private final HstoreSupport hstore;
        private int prepareThreshold;

        Handler(Statement delegate, Connection connectionProxy, VendorSettings settings, HstoreSupport hstore) {
            this.delegate = delegate;
            this.connectionProxy = connectionProxy;
            this.settings = settings;
            this.prepareThreshold = settings.prepareThreshold;
            this.hstore = hstore;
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
            if (method.getDeclaringClass() == PGStatement.class) {
                return switch (method.getName()) {
                    case "getLastOID" -> 0L;
                    case "setUseServerPrepare" -> {
                        prepareThreshold = (Boolean) args[0] ? 1 : 0;
                        yield null;
                    }
                    case "isUseServerPrepare" -> prepareThreshold != 0;
                    case "setPrepareThreshold" -> {
                        prepareThreshold = VendorSettings.normalizePrepareThreshold((Integer) args[0]);
                        yield null;
                    }
                    case "getPrepareThreshold" -> prepareThreshold;
                    case "getAdaptiveFetch" -> false;
                    default ->
                        throw new UnsupportedOperationException("org.postgresql.PGStatement." + method.getName()
                                + " is not supported by the pg-java pgjdbc compat driver");
                };
            }
            if (method.getName().equals("getConnection")) {
                return connectionProxy;
            }
            if (method.getName().equals("toString") && delegate instanceof PreparedStatement) {
                // pgjdbc renders a prepared statement's SQL with its parameter values interpolated;
                // the native toString does that -- surface it instead of the proxy wrapper's name.
                return delegate.toString();
            }
            if (method.getName().equals("setObject")
                    && args != null
                    && args.length >= 2
                    && args[1] instanceof PGobject pg
                    && pg.isNull()) {
                // A PGobject holding a null value binds SQL NULL (pgjdbc semantics); the native codec
                // would otherwise encode its null text as an empty string. All other values fall through.
                setNull(args[0]);
                return null;
            }
            if (method.getName().equals("setObject")
                    && args != null
                    && args.length >= 2
                    && args[1] instanceof java.util.Map<?, ?> map) {
                // pgjdbc binds a Map as hstore, typed with the database's resolved hstore OID (the
                // native driver would bind the Map's toString). When the database has no hstore,
                // fall through so behavior is unchanged.
                Object bound = hstore.bindValue(map);
                if (bound != null) {
                    setValue(args[0], bound);
                    return null;
                }
            }
            Object common = CompatProxies.invokeCommon(proxy, delegate, "PgCompatStatement", method, args);
            if (common != null) {
                return common;
            }
            Object result = CompatProxies.invokeOn(delegate, method, args);
            // Result sets returned to the caller carry the compat getObject(col, Class) contract.
            if (result instanceof ResultSet rs) {
                return PgResultSets.wrap(rs, connectionProxy, hstore, !settings.logServerErrorDetail);
            }
            // A prepared statement's describe-only metadata never passes through a ResultSet, so it
            // is wrapped here too; otherwise the PGResultSetMetaData cast fails on exactly the path
            // that reads column identity before executing.
            if (result instanceof ResultSetMetaData metaData) {
                return PgResultSets.wrapMetaData(metaData, connectionProxy, hstore);
            }
            return result;
        }

        /** Binds SQL NULL for a parameter addressed by index (int) or, on a callable, by name (String). */
        private void setNull(Object parameter) throws SQLException {
            if (parameter instanceof Integer index) {
                ((PreparedStatement) delegate).setNull(index, Types.OTHER);
            } else {
                ((CallableStatement) delegate).setNull((String) parameter, Types.OTHER);
            }
        }

        /** Binds a value for a parameter addressed by index (int) or, on a callable, by name (String). */
        private void setValue(Object parameter, Object value) throws SQLException {
            if (parameter instanceof Integer index) {
                ((PreparedStatement) delegate).setObject(index, value);
            } else {
                ((CallableStatement) delegate).setObject((String) parameter, value);
            }
        }
    }
}
