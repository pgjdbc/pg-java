package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import org.postgresql.client.compat.internal.HstoreSupport;
import org.postgresql.client.compat.internal.PGobjectRegistry;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.jdbc.internal.JdbcTypes;
import org.postgresql.core.Field;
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
    static ResultSet wrap(ResultSet delegate, Connection connection, HstoreSupport hstore, boolean redactServerErrors) {
        return (ResultSet) Proxy.newProxyInstance(
                PgResultSets.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                new Handler(delegate, connection, hstore, redactServerErrors));
    }

    /**
     * Wraps a native {@link ResultSetMetaData} so an unknown-typed column triggers hstore resolution
     * before its type/class name is reported: pgjdbc reports {@code hstore}/{@code java.util.Map}
     * even when the metadata is read before any row (the native metadata answers both once the codec
     * is registered).
     */
    static ResultSetMetaData wrapMetaData(ResultSetMetaData delegate, Connection connection, HstoreSupport hstore) {
        return (ResultSetMetaData) Proxy.newProxyInstance(
                PgResultSets.class.getClassLoader(),
                new Class<?>[] {ResultSetMetaData.class, PGResultSetMetaData.class},
                new MetaDataHandler(delegate, connection, hstore));
    }

    private static final class Handler implements InvocationHandler {

        /** Sentinel cached for a column with no special read shape (cannot collide with a type name). */
        private static final String NOT_SPECIAL = "";

        private final ResultSet delegate;
        private final Connection connection;
        private final HstoreSupport hstore;
        private final boolean redactServerErrors;

        /** Lazy per-column special type names ({@link #NOT_SPECIAL} for others); see {@link #specialTypeName}. */
        private String[] specialTypeNames;

        Handler(ResultSet delegate, Connection connection, HstoreSupport hstore, boolean redactServerErrors) {
            this.delegate = delegate;
            this.connection = connection;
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
                    return wrapMetaData(delegate.getMetaData(), connection, hstore);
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
                ResultSetMetaData md = delegate.getMetaData();
                if (!isDynamicType(md, columnIndex)) {
                    // A type the driver knows statically. Only bit and varbit read differently from
                    // pgjdbc; everything else already matches.
                    String typeName = md.getColumnTypeName(columnIndex);
                    cached = "bit".equals(typeName) || "varbit".equals(typeName) ? typeName : NOT_SPECIAL;
                } else if (hstore.resolve() != HstoreSupport.ABSENT
                        && "hstore".equals(md.getColumnTypeName(columnIndex))) {
                    // Registering the codec is what makes the column decode as a Map.
                    cached = "hstore";
                } else {
                    // A per-database type: resolve its class from the catalog by OID. Only the
                    // classes pgjdbc reads as PGobject (composite/base/range) get the wrap; an enum
                    // stays a String read.
                    HstoreSupport.DynamicType resolved = resolveDynamicType(md, columnIndex, hstore);
                    cached = resolved != null && resolved.readsAsPGobject() ? resolved.name() : NOT_SPECIAL;
                }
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
        int oid = columnTypeOid(md, columnIndex);
        return oid == 0 ? null : hstore.typeForOid(oid);
    }

    /** The column's type OID, or 0 when the metadata is not ours to unwrap. */
    private static int columnTypeOid(ResultSetMetaData md, int columnIndex) {
        try {
            if (!md.isWrapperFor(org.postgresql.client.core.RowMetadata.class)) {
                return 0;
            }
            return md.unwrap(org.postgresql.client.core.RowMetadata.class).columnTypeOid(columnIndex);
        } catch (SQLException e) {
            return 0;
        }
    }

    /**
     * Whether the driver's built-in type table describes this column, which is what decides whether
     * the compat layer has to do anything special with it.
     *
     * <p>This asks the OID, not the reported type name. The native metadata resolves a name for
     * every type, including the per-database ones, so "unknown" is no longer the signal that a type
     * is dynamic -- and keying on it would silently stop applying pgjdbc's read shapes.
     */
    private static boolean isDynamicType(ResultSetMetaData md, int columnIndex) {
        int oid = columnTypeOid(md, columnIndex);
        return oid != 0 && "unknown".equals(JdbcTypes.typeName(oid));
    }

    /** Routes metadata reads, resolving hstore before an unknown-typed column's names are reported. */
    private static final class MetaDataHandler implements InvocationHandler {

        private final ResultSetMetaData delegate;
        private final Connection connection;
        private final HstoreSupport hstore;

        /** Lazy per-column base names, resolved together from one catalog round trip per table OID. */
        private Map<Integer, String> baseColumnNames;

        MetaDataHandler(ResultSetMetaData delegate, Connection connection, HstoreSupport hstore) {
            this.delegate = delegate;
            this.connection = connection;
            this.hstore = hstore;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "getColumnTypeName" -> {
                    int column = (Integer) args[0];
                    // Resolving hstore registers its codec, which is also what makes the column read
                    // as a Map; do it before reporting, so metadata and values agree.
                    if (isDynamicType(delegate, column)) {
                        hstore.resolve();
                    }
                    return delegate.getColumnTypeName(column);
                }
                case "getColumnClassName" -> {
                    int column = (Integer) args[0];
                    if (isDynamicType(delegate, column)) {
                        hstore.resolve();
                    }
                    return delegate.getColumnClassName(column);
                }
                case "getBaseColumnName" -> {
                    return baseColumnName((Integer) args[0]);
                }
                case "getBaseTableName" -> {
                    // The JDBC name already answers the source table: it is resolved from the
                    // column's table OID, which is 0 for anything that is not a direct reference.
                    return delegate.getTableName((Integer) args[0]);
                }
                case "getBaseSchemaName" -> {
                    return delegate.getSchemaName((Integer) args[0]);
                }
                case "getSchemaName" -> {
                    // pgjdbc's getSchemaName is unconditionally "": it never resolved the schema, and
                    // ported code reads getBaseSchemaName when it wants one. The native driver does
                    // resolve it, so answering with the real schema here would hand ported code a
                    // value pgjdbc never gave it -- a difference that shows up as a changed qualified
                    // name rather than as an error. The resolved schema stays on getBaseSchemaName.
                    column(args[0]);
                    return "";
                }
                case "getFormat" -> {
                    return format((Integer) args[0]);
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

        /** Validates a column index by asking the delegate, so an out-of-range one still throws. */
        private void column(Object index) throws SQLException {
            delegate.getColumnType((Integer) index);
        }

        /**
         * The wire format the server used for this column. The native metadata carries it on the
         * core {@code ColumnMetadata} it unwraps to; metadata that is not ours (or a synthetic
         * descriptor) reports text, which is what a column with no wire format behind it is.
         */
        private int format(int column) throws SQLException {
            if (!delegate.isWrapperFor(RowMetadata.class)) {
                return Field.TEXT_FORMAT;
            }
            return delegate.unwrap(RowMetadata.class).columnFormat(column);
        }

        /**
         * The source column's name, looked up by the {@code (attrelid, attnum)} pair the server sent
         * in the row description. Empty for a column that is not a direct table reference (an
         * expression, literal, or aggregate carries attnum 0), and empty rather than throwing when
         * the catalog cannot be reached -- an unresolvable name is not an error, it is an absence.
         */
        private String baseColumnName(int column) throws SQLException {
            if (!delegate.isWrapperFor(RowMetadata.class)) {
                return "";
            }
            ColumnMetadata source = delegate.unwrap(RowMetadata.class).column(column);
            if (source.tableOid() == 0 || source.columnAttributeNumber() <= 0) {
                return "";
            }
            int key = source.tableOid() * 31 + source.columnAttributeNumber();
            if (baseColumnNames == null) {
                baseColumnNames = new HashMap<>();
            } else {
                String cached = baseColumnNames.get(key);
                if (cached != null) {
                    return cached;
                }
            }
            String name = lookupBaseColumnName(source.tableOid(), source.columnAttributeNumber());
            baseColumnNames.put(key, name);
            return name;
        }

        private String lookupBaseColumnName(int tableOid, int attributeNumber) {
            String sql = "SELECT attname FROM pg_catalog.pg_attribute WHERE attrelid = ? AND attnum = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, tableOid);
                statement.setInt(2, attributeNumber);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getString(1) : "";
                }
            } catch (SQLException e) {
                // A dropped table, a closed connection, or an aborted transaction all leave the
                // source column simply unidentified.
                return "";
            }
        }
    }
}
