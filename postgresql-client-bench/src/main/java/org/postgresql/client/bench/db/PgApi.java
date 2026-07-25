package org.postgresql.client.bench.db;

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

    private static final String CORE_CONNECTION = "org.postgresql.client.core.CoreConnection";

    /**
     * Whether the driver behind this connection exposes pg-java's native pipelining API
     * (ADR-0019): the JDBC connection unwraps to {@code CoreConnection}, which offers
     * {@code pipeline()}. Only pg-java's own JDBC driver does; pgjdbc and the compat layer are
     * skipped (there is no pgjdbc equivalent -- that absence is the point of the workload).
     * Never throws.
     */
    public static boolean supportsPipeline(Connection c) {
        try {
            Class<?> core = Class.forName(CORE_CONNECTION, true, c.getClass().getClassLoader());
            if (!c.isWrapperFor(core)) {
                return false;
            }
            core.getMethod("pipeline"); // present on CoreConnection; throws (caught below) if absent
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Build a reusable native-pipeline handle bound to the given connection (ADR-0019). */
    public static PipelineHandle pipelineHandle(Connection c) throws SQLException {
        try {
            ClassLoader loader = c.getClass().getClassLoader();
            Class<?> coreClass = Class.forName(CORE_CONNECTION, true, loader);
            Object core = c.unwrap(coreClass);
            Method pipeline = coreClass.getMethod("pipeline");
            Class<?> pipelineClass = Class.forName("org.postgresql.client.core.PgPipeline", true, loader);
            Method queue = pipelineClass.getMethod("queue", String.class, java.util.List.class);
            Method queueBatch = pipelineClass.getMethod("queueBatch", String.class, java.util.List.class);
            Method sync = pipelineClass.getMethod("sync");
            Method closePipeline = pipelineClass.getMethod("close");
            Class<?> statementClass = Class.forName("org.postgresql.client.core.PgPipelineStatement", true, loader);
            Method results = statementClass.getMethod("results");
            Method batchCounts = Class.forName("org.postgresql.client.core.PgPipelineBatch", true, loader)
                    .getMethod("counts");
            Class<?> streamClass = Class.forName("org.postgresql.client.core.PgResultStream", true, loader);
            Method summary = streamClass.getMethod("summary");
            Method closeStream = streamClass.getMethod("close");
            Method next = streamClass.getMethod("next");
            Method currentRow = streamClass.getMethod("currentRow");
            Class<?> rowClass = Class.forName("org.postgresql.client.core.Row", true, loader);
            Method columnCount = rowClass.getMethod("columnCount");
            Method getObject = rowClass.getMethod("getObject", int.class);
            Method affectedRows = Class.forName("org.postgresql.client.core.ResultSummary", true, loader)
                    .getMethod("affectedRowsOrElse", long.class);
            for (Method m : new Method[] {
                pipeline,
                queue,
                queueBatch,
                sync,
                closePipeline,
                results,
                batchCounts,
                summary,
                closeStream,
                next,
                currentRow,
                columnCount,
                getObject,
                affectedRows
            }) {
                m.setAccessible(true);
            }
            return new PipelineHandle(
                    core,
                    pipeline,
                    queue,
                    queueBatch,
                    sync,
                    closePipeline,
                    results,
                    batchCounts,
                    summary,
                    closeStream,
                    next,
                    currentRow,
                    columnCount,
                    getObject,
                    affectedRows);
        } catch (SQLException e) {
            throw e;
        } catch (Exception e) {
            throw new SQLException("could not obtain pg-java pipeline API: " + rootMessage(e), e);
        }
    }

    /** Cached reflective binding to pg-java's {@code CoreConnection.pipeline()} API. */
    public static final class PipelineHandle {
        private final Object core;
        private final Method pipeline;
        private final Method queue;
        private final Method queueBatch;
        private final Method sync;
        private final Method closePipeline;
        private final Method results;
        private final Method batchCounts;
        private final Method summary;
        private final Method closeStream;
        private final Method next;
        private final Method currentRow;
        private final Method columnCount;
        private final Method getObject;
        private final Method affectedRows;

        private PipelineHandle(
                Object core,
                Method pipeline,
                Method queue,
                Method queueBatch,
                Method sync,
                Method closePipeline,
                Method results,
                Method batchCounts,
                Method summary,
                Method closeStream,
                Method next,
                Method currentRow,
                Method columnCount,
                Method getObject,
                Method affectedRows) {
            this.core = core;
            this.pipeline = pipeline;
            this.queue = queue;
            this.queueBatch = queueBatch;
            this.sync = sync;
            this.closePipeline = closePipeline;
            this.results = results;
            this.batchCounts = batchCounts;
            this.summary = summary;
            this.closeStream = closeStream;
            this.next = next;
            this.currentRow = currentRow;
            this.columnCount = columnCount;
            this.getObject = getObject;
            this.affectedRows = affectedRows;
        }

        /** Opens a pipeline on the connection ({@code CoreConnection.pipeline()}). */
        public Object open() throws SQLException {
            return invoke(pipeline, core);
        }

        /** Queues one parameterized statement; returns its handle. */
        public Object queue(Object pipeline, String sql, java.util.List<?> parameters) throws SQLException {
            return invoke(queue, pipeline, sql, parameters);
        }

        /** Queues one statement bound over N parameter sets (the bulk-bind form); returns its handle. */
        public Object queueBatch(Object pipeline, String sql, java.util.List<Object[]> parameterSets)
                throws SQLException {
            return invoke(queueBatch, pipeline, sql, parameterSets);
        }

        /** Reads a bulk-bind unit's per-set update counts, blocking until every set resolves. */
        public long[] readBatchCounts(Object batchHandle) throws SQLException {
            return (long[]) invoke(batchCounts, batchHandle);
        }

        /** Appends a Sync: the section/commit boundary. */
        public void sync(Object pipeline) throws SQLException {
            invoke(sync, pipeline);
        }

        /** Reads one statement handle's update count (drains its result stream). */
        public long readCount(Object statementHandle) throws SQLException {
            Object stream = invoke(results, statementHandle);
            try {
                Object resultSummary = invoke(summary, stream);
                return resultSummary == null ? 0L : (long) invoke(affectedRows, resultSummary, 0L);
            } finally {
                invoke(closeStream, stream);
            }
        }

        /**
         * Streams one statement handle's rows, decoding every column of each (via {@code getObject},
         * exercising the row/codec path like the non-pipelined selects), and returns the row count.
         * A command-only result yields zero rows.
         */
        public int readRows(Object statementHandle) throws SQLException {
            Object stream = invoke(results, statementHandle);
            try {
                int rowCount = 0;
                while ((boolean) invoke(next, stream)) {
                    Object row = invoke(currentRow, stream);
                    int cols = (int) invoke(columnCount, row);
                    for (int i = 1; i <= cols; i++) {
                        invoke(getObject, row, i);
                    }
                    rowCount++;
                }
                return rowCount;
            } finally {
                invoke(closeStream, stream);
            }
        }

        /** Closes the pipeline, releasing the connection. */
        public void close(Object pipeline) throws SQLException {
            invoke(closePipeline, pipeline);
        }

        private static Object invoke(Method m, Object target, Object... args) throws SQLException {
            try {
                return m.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw asSqlException(e.getCause());
            } catch (IllegalAccessException e) {
                throw new SQLException("pipeline invocation failed: " + rootMessage(e), e);
            }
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
