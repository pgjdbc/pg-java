package com.jackdb.pgjava.bench.db;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Reflective access to PostgreSQL-driver-specific APIs (COPY, async
 * notifications) that have no JDBC-standard equivalent.
 *
 * <p>Everything here is resolved reflectively off the <em>connection's own</em>
 * class loader rather than by compiling against {@code org.postgresql.*}. This
 * is deliberate: in {@code --driver-jar} mode the driver lives in a child
 * {@link java.net.URLClassLoader} that our own classes cannot see, so a direct
 * compile-time reference would fail with {@code NoClassDefFoundError} at
 * runtime. Going through the connection instance keeps these workloads working
 * whether the driver is on the classpath or loaded dynamically, and works
 * against any driver exposing {@code org.postgresql.PGConnection} -- real pgjdbc
 * or pg-java's pgjdbc-compat layer.
 *
 * <p>All reflection happens once, in workload {@code setup}; the returned
 * handles cache their {@link Method}s so the timed loop only pays a plain
 * reflective invoke.
 */
public final class PgApi {

    private static final String PG_CONNECTION = "org.postgresql.PGConnection";

    private PgApi() {}

    private static Class<?> pgConnectionInterface(Connection c) throws SQLException {
        try {
            return Class.forName(PG_CONNECTION, true, c.getClass().getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new SQLException(
                    "not a PostgreSQL driver connection: " + PG_CONNECTION + " is not visible from "
                            + c.getClass().getName(),
                    e);
        }
    }

    /**
     * Whether the driver behind this connection exposes the pgjdbc COPY API
     * ({@code org.postgresql.PGConnection.getCopyAPI()}). The COPY workloads probe
     * this up front so they can be skipped on a driver that lacks the interface --
     * e.g. pg-java's native driver, which is not an {@code org.postgresql.PGConnection}
     * -- instead of running into a guaranteed failure. Never throws.
     */
    public static boolean supportsCopy(Connection c) {
        try {
            Class<?> iface = Class.forName(PG_CONNECTION, true, c.getClass().getClassLoader());
            if (!c.isWrapperFor(iface)) {
                return false;
            }
            Object pgConn = c.unwrap(iface);
            return iface.getMethod("getCopyAPI").invoke(pgConn) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** Build a reusable COPY handle bound to the given connection. */
    public static CopyHandle copyHandle(Connection c) throws SQLException {
        try {
            Class<?> iface = pgConnectionInterface(c);
            Object pgConn = c.unwrap(iface);
            Object copyManager = iface.getMethod("getCopyAPI").invoke(pgConn);
            Method copyIn = copyManager.getClass().getMethod("copyIn", String.class, InputStream.class);
            Method copyOut = copyManager.getClass().getMethod("copyOut", String.class, OutputStream.class);
            copyIn.setAccessible(true);
            copyOut.setAccessible(true);
            return new CopyHandle(copyManager, copyIn, copyOut);
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            throw new SQLException("could not obtain PostgreSQL CopyManager: " + rootMessage(e), e);
        }
    }

    /** Build a reusable async-notification handle bound to the given connection. */
    public static NotifyHandle notifyHandle(Connection c) throws SQLException {
        try {
            Class<?> iface = pgConnectionInterface(c);
            Object pgConn = c.unwrap(iface);
            Method getNotifications = iface.getMethod("getNotifications");
            getNotifications.setAccessible(true);
            return new NotifyHandle(pgConn, getNotifications);
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            throw new SQLException("could not access PostgreSQL notifications: " + rootMessage(e), e);
        }
    }

    /** Cached reflective binding to a driver {@code CopyManager}. */
    public static final class CopyHandle {
        private final Object copyManager;
        private final Method copyIn;
        private final Method copyOut;

        private CopyHandle(Object copyManager, Method copyIn, Method copyOut) {
            this.copyManager = copyManager;
            this.copyIn = copyIn;
            this.copyOut = copyOut;
        }

        /** {@code COPY ... FROM STDIN}; returns the number of rows written. */
        public long copyIn(String sql, InputStream from) throws SQLException {
            return (long) invoke(copyIn, sql, from);
        }

        /** {@code COPY ... TO STDOUT}; returns the number of rows read. */
        public long copyOut(String sql, OutputStream to) throws SQLException {
            return (long) invoke(copyOut, sql, to);
        }

        private Object invoke(Method m, Object sql, Object stream) throws SQLException {
            try {
                return m.invoke(copyManager, sql, stream);
            } catch (InvocationTargetException e) {
                throw asSqlException(e.getCause());
            } catch (IllegalAccessException e) {
                throw new SQLException("copy invocation failed: " + rootMessage(e), e);
            }
        }
    }

    /** Cached reflective binding to {@code PGConnection.getNotifications()}. */
    public static final class NotifyHandle {
        private final Object pgConn;
        private final Method getNotifications;

        private NotifyHandle(Object pgConn, Method getNotifications) {
            this.pgConn = pgConn;
            this.getNotifications = getNotifications;
        }

        /** Drain pending notifications; returns how many were delivered. */
        public int poll() throws SQLException {
            try {
                Object[] notifications = (Object[]) getNotifications.invoke(pgConn);
                return notifications == null ? 0 : notifications.length;
            } catch (InvocationTargetException e) {
                throw asSqlException(e.getCause());
            } catch (IllegalAccessException e) {
                throw new SQLException("getNotifications failed: " + rootMessage(e), e);
            }
        }
    }

    private static SQLException asSqlException(Throwable cause) {
        if (cause instanceof SQLException sqlException) {
            return sqlException;
        }
        return new SQLException(cause == null ? "unknown error" : cause.getMessage(), cause);
    }

    private static String rootMessage(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
