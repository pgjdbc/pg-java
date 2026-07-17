package org.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.postgresql.internal.PGobjectRegistry;
import org.postgresql.util.PGobject;

/**
 * Wraps a native {@link ResultSet} so its {@code getObject(col, Class)} follows pgjdbc's contract for a
 * SQL NULL read as a {@link PGobject} type: pgjdbc returns a <em>non-null</em> instance of the column
 * type's {@code PGobject} subclass carrying a null value (e.g. {@code getObject(1, PGobject.class)} on a
 * {@code null::box} returns a {@code PGbox} whose type is {@code "box"} and whose value is null), while
 * plain {@code getObject(col)} still returns Java {@code null}. Everything else forwards to the native
 * result set, which is JDBC-4.2 correct on its own.
 */
final class PgResultSets {

    private PgResultSets() {}

    /** Wraps {@code delegate} so its typed {@code getObject} answers pgjdbc's PGobject NULL contract. */
    static ResultSet wrap(ResultSet delegate) {
        return (ResultSet) Proxy.newProxyInstance(
                PgResultSets.class.getClassLoader(), new Class<?>[] {ResultSet.class}, new Handler(delegate));
    }

    private static final class Handler implements InvocationHandler {

        private final ResultSet delegate;

        Handler(ResultSet delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "getObject" -> {
                    // getObject(int|String, Class): only the typed overload (args[1] is a Class) carries
                    // the PGobject NULL contract; getObject(col, Map) and getObject(col) fall through.
                    if (args != null && args.length == 2 && args[1] instanceof Class<?> type) {
                        return getObject(args[0], type);
                    }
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
}
