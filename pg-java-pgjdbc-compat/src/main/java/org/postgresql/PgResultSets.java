package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import org.postgresql.client.compat.internal.HstoreSupport;
import org.postgresql.client.compat.internal.PGobjectRegistry;
import org.postgresql.util.PGobject;

/**
 * Wraps a native {@link ResultSet} so its reads follow pgjdbc's contracts where the native shapes
 * differ:
 *
 * <ul>
 *   <li>{@code getObject(col, Class)} on a SQL NULL read as a {@link PGobject} type returns a
 *       <em>non-null</em> instance of the column type's {@code PGobject} subclass carrying a null
 *       value (e.g. on a {@code null::box}, a {@code PGbox} whose value is null), while plain
 *       {@code getObject(col)} still returns Java {@code null}.
 *   <li>Untyped {@code getObject(col)} on a bit string wider than one bit, or any varbit, returns a
 *       {@link PGobject} carrying the 0/1 text (the native driver returns the plain String).
 *   <li>An {@code hstore} column reads as {@code Map} : the first encounter with an unknown-typed
 *       column resolves the database's hstore OID through {@link HstoreSupport} (registering the
 *       codec on the core connection), and {@link #wrapMetaData result-set metadata} reports
 *       {@code hstore}/{@code java.util.Map} the way pgjdbc's does.
 * </ul>
 *
 * <p>Everything else forwards to the native result set, which is JDBC-4.2 correct on its own.
 */
final class PgResultSets {

    private PgResultSets() {}

    /** Wraps {@code delegate} so its reads answer the pgjdbc contracts above. */
    static ResultSet wrap(ResultSet delegate, HstoreSupport hstore, boolean redactServerErrors) {
        return (ResultSet) Proxy.newProxyInstance(
                PgResultSets.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                new Handler(delegate, hstore, redactServerErrors));
    }

    /**
     * Wraps a native {@link ResultSetMetaData} so an unknown-typed column triggers hstore resolution
     * before its type/class name is reported: pgjdbc reports {@code hstore}/{@code java.util.Map}
     * even when the metadata is read before any row (the native metadata answers both once the codec
     * is registered).
     */
    static ResultSetMetaData wrapMetaData(ResultSetMetaData delegate, HstoreSupport hstore) {
        return (ResultSetMetaData) Proxy.newProxyInstance(
                PgResultSets.class.getClassLoader(),
                new Class<?>[] {ResultSetMetaData.class},
                new MetaDataHandler(delegate, hstore));
    }

    private static final class Handler implements InvocationHandler {

        /** Sentinel cached for a column with no special read shape (cannot collide with a type name). */
        private static final String NOT_SPECIAL = "";

        private final ResultSet delegate;
        private final HstoreSupport hstore;
        private final boolean redactServerErrors;

        /** Lazy per-column special type names ({@link #NOT_SPECIAL} for others); see {@link #specialTypeName}. */
        private String[] specialTypeNames;

        Handler(ResultSet delegate, HstoreSupport hstore, boolean redactServerErrors) {
            this.delegate = delegate;
            this.hstore = hstore;
            this.redactServerErrors = redactServerErrors;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            try {
                return invokeInner(proxy, method, args);
            } catch (SQLException e) {
                // Present the exception the way pgjdbc's surface does: plain SQLExceptions retype
                // to PSQLException, and logServerErrorDetail=false strips sensitive message parts
                // (a streaming read can carry a server error).
                throw ServerErrorRedaction.shape(e, redactServerErrors);
            }
        }

        private Object invokeInner(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "getObject" -> {
                    // getObject(int|String, Class): only the typed overload (args[1] is a Class) carries
                    // the PGobject NULL contract; getObject(col, Map) falls through.
                    if (args != null && args.length == 2 && args[1] instanceof Class<?> type) {
                        return getObject(args[0], type);
                    }
                    // Untyped getObject(int|String): bit/varbit and hstore read shapes.
                    if (args != null && args.length == 1) {
                        return getObjectUntyped(args[0]);
                    }
                }
                case "getMetaData" -> {
                    return wrapMetaData(delegate.getMetaData(), hstore);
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
                    return "PgCompatResultSet[" + delegate + "]";
                }
                default -> {
                    // fall through to the native result set
                }
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        /**
         * pgjdbc's untyped {@code getObject} returns a {@link PGobject} for a bit string wider than
         * one bit ({@code bit(n>1)}) and for every {@code varbit} (the native driver returns Boolean
         * for a single bit and the plain 0/1 String otherwise), and a {@code Map} for hstore (whose
         * codec registers on first encounter, so the value may have decoded as text this once).
         */
        private Object getObjectUntyped(Object column) throws SQLException {
            int columnIndex = column instanceof Integer i ? i : delegate.findColumn((String) column);
            Object value = delegate.getObject(columnIndex);
            if (!(value instanceof String text)) {
                return value;
            }
            String typeName = specialTypeName(columnIndex);
            if (typeName == null) {
                return value;
            }
            if ("hstore".equals(typeName)) {
                // The codec registered after this row's value decoded as text; re-decode through it.
                return delegate.getObject(columnIndex);
            }
            // bit/varbit, or a dynamically-resolved type the driver has no mapping for (composite,
            // enum, domain, extension type): pgjdbc surfaces these as a PGobject carrying the text.
            PGobject object = new PGobject();
            object.setType(typeName);
            object.setValue(text);
            return object;
        }

        /**
         * The column's type name if its untyped read has a special pgjdbc shape -- bit, varbit,
         * hstore, or any type the static tables do not know (composite/enum/domain/extension,
         * resolved from the catalog by OID) -- else null for types whose native read shape already
         * matches pgjdbc. An unknown-typed column triggers one hstore resolution so a
         * fresh-connection read can identify it. Resolved through the metadata once per column and
         * cached so per-row String reads of ordinary text columns stay cheap.
         */
        private String specialTypeName(int columnIndex) throws SQLException {
            String[] cache = specialTypeNames;
            if (cache == null) {
                cache = specialTypeNames = new String[delegate.getMetaData().getColumnCount()];
            }
            if (columnIndex < 1 || columnIndex > cache.length) {
                return null; // out-of-range surfaces from the delegate's own read, not from here
            }
            String cached = cache[columnIndex - 1];
            if (cached == null) {
                String typeName = delegate.getMetaData().getColumnTypeName(columnIndex);
                if ("unknown".equals(typeName) && hstore.resolve() != HstoreSupport.ABSENT) {
                    // The codec registration may have given the column a name (hstore); re-read it.
                    typeName = delegate.getMetaData().getColumnTypeName(columnIndex);
                }
                cached = switch (typeName) {
                    case "bit", "varbit", "hstore" -> typeName;
                    case "unknown" -> {
                        // Still unknown to the static tables: resolve name and class from the
                        // catalog by the column's OID. Only the classes pgjdbc reads as PGobject
                        // (composite/base/range) get the wrap; an enum stays a String read.
                        HstoreSupport.DynamicType resolved =
                                resolveDynamicType(delegate.getMetaData(), columnIndex, hstore);
                        yield resolved != null && resolved.readsAsPGobject() ? resolved.name() : NOT_SPECIAL;
                    }
                    default -> NOT_SPECIAL; // a statically-known type: the native shape matches pgjdbc
                };
                cache[columnIndex - 1] = cached;
            }
            return NOT_SPECIAL.equals(cached) ? null : cached;
        }

        private Object getObject(Object column, Class<?> type) throws SQLException {
            int columnIndex = column instanceof Integer i ? i : delegate.findColumn((String) column);
            Object value = delegate.getObject(columnIndex, type);
            if (value != null || !PGobject.class.isAssignableFrom(type) || !delegate.wasNull()) {
                return value;
            }
            // SQL NULL requested as a PGobject type: return a typed instance with a null value, choosing
            // the column type's registered subclass (e.g. box -> PGbox) even when PGobject.class is asked.
            String typeName = delegate.getMetaData().getColumnTypeName(columnIndex);
            Class<? extends PGobject> concrete = PGobjectRegistry.subtypeFor(typeName);
            if (concrete == null) {
                concrete = type.asSubclass(PGobject.class);
            }
            try {
                PGobject object = concrete.getConstructor().newInstance();
                object.setType(typeName);
                object.setValue(null); // enter the type's null state so getValue() returns null
                return object;
            } catch (ReflectiveOperationException e) {
                // No usable no-arg constructor: fall back to the native (null) value rather than fail.
                return value;
            }
        }
    }

    /**
     * Resolves an unknown-typed column's real type (name and class) from the catalog by its OID,
     * reached through the native metadata's {@code unwrap(RowMetadata.class)}. Returns null when
     * the OID is not exposed (detached/foreign metadata) or the catalog does not know it.
     */
    private static HstoreSupport.DynamicType resolveDynamicType(
            ResultSetMetaData md, int columnIndex, HstoreSupport hstore) {
        try {
            if (!md.isWrapperFor(org.postgresql.client.core.RowMetadata.class)) {
                return null;
            }
            int oid = md.unwrap(org.postgresql.client.core.RowMetadata.class).columnTypeOid(columnIndex);
            return hstore.typeForOid(oid);
        } catch (SQLException e) {
            return null;
        }
    }

    /** Routes metadata reads, resolving hstore before an unknown-typed column's names are reported. */
    private static final class MetaDataHandler implements InvocationHandler {

        private final ResultSetMetaData delegate;
        private final HstoreSupport hstore;

        MetaDataHandler(ResultSetMetaData delegate, HstoreSupport hstore) {
            this.delegate = delegate;
            this.hstore = hstore;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "getColumnTypeName" -> {
                    int column = (Integer) args[0];
                    String name = delegate.getColumnTypeName(column);
                    if ("unknown".equals(name) && hstore.resolve() != HstoreSupport.ABSENT) {
                        name = delegate.getColumnTypeName(column);
                    }
                    if ("unknown".equals(name)) {
                        // A type the static tables do not know: report the real catalog name, as
                        // pgjdbc does (composite/enum/extension types). Pseudo-types (the actual
                        // 'unknown' type) keep the native name.
                        HstoreSupport.DynamicType resolved = resolveDynamicType(delegate, column, hstore);
                        if (resolved != null && resolved.typtype() != 'p') {
                            return resolved.name();
                        }
                    }
                    return name;
                }
                case "getColumnClassName" -> {
                    int column = (Integer) args[0];
                    String name = delegate.getColumnClassName(column);
                    if (String.class.getName().equals(name)
                            && "unknown".equals(delegate.getColumnTypeName(column))
                            && hstore.resolve() != HstoreSupport.ABSENT) {
                        return delegate.getColumnClassName(column);
                    }
                    return name;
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
                    return "PgCompatResultSetMetaData[" + delegate + "]";
                }
                default -> {
                    // fall through to the native metadata
                }
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }
}
