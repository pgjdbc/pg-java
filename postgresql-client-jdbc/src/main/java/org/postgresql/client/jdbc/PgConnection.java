package org.postgresql.client.jdbc;

import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.ClientInfoStatus;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLClientInfoException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.SQLXML;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Struct;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;
import org.postgresql.client.core.IsolationLevel;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.jdbc.batch.BatchArrayRewriter;
import org.postgresql.client.jdbc.batch.BatchValuesRewriter;
import org.postgresql.client.jdbc.internal.JdbcArray;
import org.postgresql.client.jdbc.internal.JdbcTypes;

/**
 * A JDBC {@link Connection} backed by a core {@link org.postgresql.client.core.PgConnection} (C23.4).
 *
 * <p>This is a thin adapter: autocommit, isolation, read-only, savepoints, and lifecycle delegate
 * to the core connection, which owns the wire protocol and session state. Single-threaded per use
 * like the core connection (ADR-0005). Unsupported optional features throw
 * {@link SQLFeatureNotSupportedException} rather than silently doing nothing.
 */
public final class PgConnection implements Connection {

    private final org.postgresql.client.core.PgConnection core;
    private final PgConnectionConfig config;
    private final BatchArrayRewriter batchRewriter;
    private final BatchValuesRewriter batchValuesRewriter;

    /** Largest number of distinct JDBC SQL strings whose parse is cached per connection (task 4). */
    private static final int PARSED_SQL_CACHE_MAX = 256;

    // A bounded LRU of JDBC SQL -> its ParsedSql, so an app that re-prepareStatements the same SQL
    // (without reusing the PreparedStatement) does not re-parse it each time (task 4c). ParsedSql is
    // immutable and the parse is pure given the fixed (escapeProcessing, replacePlaceholders) flags the
    // PreparedStatement constructor uses, so sharing an entry is safe. Single-threaded per use (ADR-0005).
    private final Map<String, ParsedSql> parsedSqlCache = new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ParsedSql> eldest) {
            return size() > PARSED_SQL_CACHE_MAX;
        }
    };

    private boolean closed;
    private int holdability = ResultSet.HOLD_CURSORS_OVER_COMMIT;
    private Duration networkTimeout = Duration.ZERO;
    private int savepointCounter;

    /**
     * @param batchRewriter the resolved {@code rewriteBatchUsingArrays} rewriter (ADR-0014), or
     *     {@code null} when batch array-rewriting is disabled
     * @param batchValuesRewriter the resolved {@code rewriteBatchUsingMultipleValues} rewriter
     *     (ADR-0016), or {@code null} when multi-values rewriting is disabled (including when it was
     *     superseded by the array rewriter because both were enabled)
     */
    public PgConnection(
            org.postgresql.client.core.PgConnection core,
            PgConnectionConfig config,
            BatchArrayRewriter batchRewriter,
            BatchValuesRewriter batchValuesRewriter) {
        this.core = core;
        this.config = config;
        this.batchRewriter = batchRewriter;
        this.batchValuesRewriter = batchValuesRewriter;
    }

    /** The underlying core connection (package-internal, for the statement adapters). */
    org.postgresql.client.core.PgConnection core() {
        return core;
    }

    PgConnectionConfig config() {
        return config;
    }

    /**
     * The configured batch array-rewriter (ADR-0014), or empty when disabled. Also empty on
     * servers older than 9.4: the rewritten form relies on multi-argument {@code unnest(...)},
     * so batches there quietly keep the per-element loop instead of failing at execute.
     */
    java.util.Optional<BatchArrayRewriter> batchArrayRewriter() {
        if (batchRewriter == null || !core.capabilities().serverVersion().atLeast(9, 4)) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(batchRewriter);
    }

    /**
     * The configured multi-row {@code VALUES} batch-rewriter (ADR-0016), or empty when disabled. Unlike
     * the array rewriter this needs no server-version gate: a multi-row {@code VALUES} statement is plain
     * SQL supported by every server pg-java targets.
     */
    java.util.Optional<BatchValuesRewriter> batchMultiValuesRewriter() {
        return java.util.Optional.ofNullable(batchValuesRewriter);
    }

    void checkOpen() throws SQLException {
        if (closed) {
            throw new SQLException("connection is closed");
        }
    }

    // -- Statements (wired in C23.6 / C23.8). --

    @Override
    public Statement createStatement() throws SQLException {
        return createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, holdability);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
        return createStatement(resultSetType, resultSetConcurrency, holdability);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability)
            throws SQLException {
        checkOpen();
        checkResultSetParams(resultSetType, resultSetConcurrency, resultSetHoldability);
        return new PgStatement(this, resultSetType, resultSetConcurrency);
    }

    /** Rejects unknown ResultSet type/concurrency/holdability values (invalid parameter, 22023). */
    private static void checkResultSetParams(int type, int concurrency, int holdability) throws SQLException {
        if (type != ResultSet.TYPE_FORWARD_ONLY
                && type != ResultSet.TYPE_SCROLL_INSENSITIVE
                && type != ResultSet.TYPE_SCROLL_SENSITIVE) {
            throw new SQLException("Unknown ResultSet type setting: " + type + ".", "22023");
        }
        if (concurrency != ResultSet.CONCUR_READ_ONLY && concurrency != ResultSet.CONCUR_UPDATABLE) {
            throw new SQLException("Unknown ResultSet concurrency setting: " + concurrency + ".", "22023");
        }
        if (holdability != ResultSet.HOLD_CURSORS_OVER_COMMIT && holdability != ResultSet.CLOSE_CURSORS_AT_COMMIT) {
            throw new SQLException("Unknown ResultSet holdability setting: " + holdability + ".", "22023");
        }
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        return prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, holdability);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency)
            throws SQLException {
        return prepareStatement(sql, resultSetType, resultSetConcurrency, holdability);
    }

    @Override
    public PreparedStatement prepareStatement(
            String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
        checkOpen();
        checkResultSetParams(resultSetType, resultSetConcurrency, resultSetHoldability);
        return new PgPreparedStatement(
                this, sql, resultSetType, resultSetConcurrency, Statement.NO_GENERATED_KEYS, null);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
        checkOpen();
        return new PgPreparedStatement(
                this, sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, autoGeneratedKeys, null);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException {
        if (columnIndexes == null || columnIndexes.length == 0) {
            return prepareStatement(sql); // no keys wanted
        }
        checkOpen();
        PgPreparedStatement statement = new PgPreparedStatement(
                this,
                sql,
                ResultSet.TYPE_FORWARD_ONLY,
                ResultSet.CONCUR_READ_ONLY,
                Statement.RETURN_GENERATED_KEYS,
                null);
        // RETURNING *, narrowed to the requested table ordinals when the keys are read (N3.10).
        statement.narrowGeneratedKeysTo(columnIndexes);
        return statement;
    }

    @Override
    public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
        checkOpen();
        return new PgPreparedStatement(
                this,
                sql,
                ResultSet.TYPE_FORWARD_ONLY,
                ResultSet.CONCUR_READ_ONLY,
                Statement.RETURN_GENERATED_KEYS,
                columnNames);
    }

    @Override
    public CallableStatement prepareCall(String sql) throws SQLException {
        return prepareCall(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, holdability);
    }

    @Override
    public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
        return prepareCall(sql, resultSetType, resultSetConcurrency, holdability);
    }

    @Override
    public CallableStatement prepareCall(
            String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
        checkOpen();
        checkResultSetParams(resultSetType, resultSetConcurrency, resultSetHoldability);
        return new PgCallableStatement(this, sql, resultSetType, resultSetConcurrency);
    }

    @Override
    public String nativeSQL(String sql) throws SQLException {
        try {
            return SqlParser.parse(sql, true).nativeSql();
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e); // an unsupported escape must surface as SQLException (F8)
        }
    }

    /**
     * Parses JDBC SQL for a {@link PgPreparedStatement} (escape processing on, placeholders rewritten),
     * caching the result per connection so a caller that re-prepares the same SQL without reusing the
     * statement does not re-parse it (task 4c).
     */
    ParsedSql parsePreparedSql(String sql) {
        ParsedSql cached = parsedSqlCache.get(sql);
        if (cached != null) {
            return cached;
        }
        ParsedSql parsed = SqlParser.parse(sql, true, true);
        parsedSqlCache.put(sql, parsed);
        return parsed;
    }

    // -- Transactions. --

    /**
     * The streaming (nonzero fetch size) result set currently open on this connection, if any.
     * Core allows one active stream and refuses other work while it is open, so a transaction
     * boundary must close it first -- the JDBC model, where ending a transaction closes open
     * cursors. Without this, a teardown-style {@code setAutoCommit(true)} with an open cursor
     * throws "connection is busy" and the caller typically leaks the connection with its
     * transaction (and server-side locks) still alive; pgjdbc's AdaptiveFetchSizeTest deadlocked
     * an entire suite run through exactly that chain.
     */
    private PgResultSet activeStreamingResult;

    /** Records the streaming result set a statement just opened (at most one exists at a time). */
    void trackStreamingResult(PgResultSet resultSet) {
        this.activeStreamingResult = resultSet;
    }

    /** Closes the active streaming result, if any, so a transaction-boundary call can proceed. */
    private void releaseActiveStreamingResult() throws SQLException {
        PgResultSet active = activeStreamingResult;
        activeStreamingResult = null;
        if (active != null) {
            active.close();
        }
    }

    @Override
    public void setAutoCommit(boolean autoCommit) throws SQLException {
        checkOpen();
        try {
            if (autoCommit != core.isAutoCommit()) {
                // The mode change ends any open transaction (JDBC: the transaction is committed),
                // which closes open cursors -- release the stream so the boundary can proceed.
                releaseActiveStreamingResult();
            }
            core.setAutoCommit(autoCommit);
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        checkOpen();
        return core.isAutoCommit();
    }

    @Override
    public void commit() throws SQLException {
        checkOpen();
        if (core.isAutoCommit()) {
            throw new SQLException("commit() is not allowed in auto-commit mode");
        }
        // Ending the transaction closes open cursors (JDBC CLOSE_CURSORS_AT_COMMIT semantics).
        releaseActiveStreamingResult();
        try {
            core.commit();
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public void rollback() throws SQLException {
        checkOpen();
        if (core.isAutoCommit()) {
            throw new SQLException("rollback() is not allowed in auto-commit mode");
        }
        // Ending the transaction closes open cursors, same as commit().
        releaseActiveStreamingResult();
        try {
            core.rollback();
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        checkOpen();
        // toIsolationLevel throws a checked SQLException for an invalid level; that passes straight
        // through the RuntimeException catch below, preserving the "invalid isolation level" behavior.
        try {
            core.setTransactionIsolation(toIsolationLevel(level));
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        checkOpen();
        // The level can change under the client-side config via SQL (SET [SESSION|LOCAL]
        // TRANSACTION ISOLATION LEVEL ..., or a BEGIN with an isolation clause), so ask the server,
        // as pgjdbc does. Inside a transaction this reports the transaction's level; outside it,
        // the session default the next transaction will use.
        try (PgResultStream rs = core.execute("SHOW transaction_isolation")) {
            if (!rs.next()) {
                throw new SQLException("SHOW transaction_isolation returned no row");
            }
            String level = rs.currentRow().getString(1);
            return switch (level) {
                case "read uncommitted" -> Connection.TRANSACTION_READ_UNCOMMITTED;
                case "read committed" -> Connection.TRANSACTION_READ_COMMITTED;
                case "repeatable read" -> Connection.TRANSACTION_REPEATABLE_READ;
                case "serializable" -> Connection.TRANSACTION_SERIALIZABLE;
                default -> throw new SQLException("unexpected transaction_isolation value: " + level);
            };
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    private static IsolationLevel toIsolationLevel(int level) throws SQLException {
        return switch (level) {
            case Connection.TRANSACTION_READ_UNCOMMITTED -> IsolationLevel.READ_UNCOMMITTED;
            case Connection.TRANSACTION_READ_COMMITTED -> IsolationLevel.READ_COMMITTED;
            case Connection.TRANSACTION_REPEATABLE_READ -> IsolationLevel.REPEATABLE_READ;
            case Connection.TRANSACTION_SERIALIZABLE -> IsolationLevel.SERIALIZABLE;
            default -> throw new SQLException("invalid transaction isolation level: " + level);
        };
    }

    @Override
    public void setReadOnly(boolean readOnly) throws SQLException {
        checkOpen();
        try {
            core.setReadOnly(readOnly);
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        checkOpen();
        return core.isReadOnly();
    }

    // -- Savepoints (wired in C23.11). --

    @Override
    public Savepoint setSavepoint() throws SQLException {
        checkOpen();
        requireInTransaction();
        PgSavepoint savepoint = PgSavepoint.unnamed(++savepointCounter);
        establishSavepoint(savepoint);
        return savepoint;
    }

    @Override
    public Savepoint setSavepoint(String name) throws SQLException {
        checkOpen();
        requireInTransaction();
        PgSavepoint savepoint = PgSavepoint.named(name);
        establishSavepoint(savepoint);
        return savepoint;
    }

    private void requireInTransaction() throws SQLException {
        if (core.isAutoCommit()) {
            throw new SQLException("cannot set a savepoint in auto-commit mode");
        }
    }

    private void establishSavepoint(PgSavepoint savepoint) throws SQLException {
        try {
            core.savepoint(savepoint.serverName());
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public void rollback(Savepoint savepoint) throws SQLException {
        checkOpen();
        try {
            core.rollbackToSavepoint(asPgSavepoint(savepoint).serverName());
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public void releaseSavepoint(Savepoint savepoint) throws SQLException {
        checkOpen();
        try {
            core.releaseSavepoint(asPgSavepoint(savepoint).serverName());
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    private static PgSavepoint asPgSavepoint(Savepoint savepoint) throws SQLException {
        if (savepoint instanceof PgSavepoint pg) {
            return pg;
        }
        throw new SQLException("savepoint was not created by this driver");
    }

    // -- Lifecycle. --

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            core.close();
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public boolean isValid(int timeout) throws SQLException {
        if (timeout < 0) {
            throw new SQLException("timeout must be >= 0");
        }
        if (closed) {
            return false;
        }
        try {
            // isValid(int) is in seconds; 0 means "no timeout" -- Duration.ZERO maps to an unbounded
            // socket read in core, matching the JDBC contract. Route through the bounded overload so a
            // hung server cannot make isValid(timeout) block past its deadline.
            return core.isValid(java.time.Duration.ofSeconds(timeout));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // -- Metadata (wired in C23.12). --

    @Override
    public DatabaseMetaData getMetaData() throws SQLException {
        checkOpen();
        return new PgDatabaseMetaData(this);
    }

    @Override
    public String getCatalog() throws SQLException {
        checkOpen();
        return config.database();
    }

    @Override
    public void setCatalog(String catalog) throws SQLException {
        checkOpen();
        // PostgreSQL cannot switch database on an open connection; ignore per the JDBC contract.
    }

    /**
     * Points the session at one schema, or resets the search path to its defaults when
     * {@code schema} is null (JDBC leaves null undefined; that is what pgjdbc does with it, and the
     * defaults are the only thing "no schema" can mean).
     *
     * <p>The name is passed as a quoted identifier, so a schema whose name has a space or an upper
     * case letter -- both legal, and both destroyed by an unquoted search_path element -- reaches
     * the server as the caller wrote it.
     */
    @Override
    public void setSchema(String schema) throws SQLException {
        checkOpen();
        try {
            core.setSearchPath(schema == null ? null : SqlIdentifiers.quote(schema));
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public String getSchema() throws SQLException {
        checkOpen();
        try (PgResultStream stream = core.execute("select pg_catalog.current_schema()")) {
            return stream.next() ? stream.currentRow().getString(1) : null;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    // -- Warnings. --

    @Override
    public SQLWarning getWarnings() throws SQLException {
        checkOpen();
        return PgSqlExceptions.toWarningChain(core.warnings(), 0);
    }

    @Override
    public void clearWarnings() throws SQLException {
        checkOpen();
        core.clearWarnings();
    }

    // -- Holdability. --

    @Override
    public void setHoldability(int holdability) throws SQLException {
        if (holdability != ResultSet.HOLD_CURSORS_OVER_COMMIT && holdability != ResultSet.CLOSE_CURSORS_AT_COMMIT) {
            throw new SQLException("invalid holdability: " + holdability);
        }
        this.holdability = holdability;
    }

    @Override
    public int getHoldability() throws SQLException {
        return holdability;
    }

    // -- Type/LOB factories (mostly unsupported in the first cut). --

    @Override
    public Map<String, Class<?>> getTypeMap() throws SQLException {
        return Map.of();
    }

    @Override
    public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
        throw new SQLFeatureNotSupportedException("custom type maps are not supported");
    }

    @Override
    public Clob createClob() {
        return new PgClob("");
    }

    @Override
    public Blob createBlob() {
        return new PgBlob(new byte[0]);
    }

    @Override
    public NClob createNClob() {
        return new PgClob("");
    }

    @Override
    public SQLXML createSQLXML() {
        return new PgSQLXML(null);
    }

    @Override
    public Array createArrayOf(String typeName, Object[] elements) throws SQLException {
        return createArrayOf(typeName, (Object) elements);
    }

    /**
     * Array factory accepting any array shape, including primitive and multi-dimensional arrays
     * ({@code boolean[]}, {@code int[][]}, ...) that do not fit the JDBC {@code Object[]} signature. This
     * mirrors pgjdbc's widened {@code createArrayOf(String, Object)} so ported code that binds a primitive
     * array works.
     */
    public Array createArrayOf(String typeName, Object elements) throws SQLException {
        int elementOid = JdbcTypes.oidForName(typeName);
        if (elements == null) {
            // A null elements array is a SQL NULL of the array type (pgjdbc semantics): a real
            // Array whose getArray() is null, binding as a typed NULL.
            return new JdbcArray(null, elementOid, ResultSets::forArray);
        }
        return new JdbcArray(JdbcArray.toList(elements, elementOid), elementOid, ResultSets::forArray);
    }

    @Override
    public Struct createStruct(String typeName, Object[] attributes) {
        return new PgStruct(typeName, attributes);
    }

    // -- Client info. --

    @Override
    public void setClientInfo(String name, String value) throws SQLClientInfoException {
        if (!"ApplicationName".equalsIgnoreCase(name)) {
            // JDBC: a client-info property the driver does not support must fail with the
            // property named in the failure map, not silently vanish (N1.21).
            throw new SQLClientInfoException(
                    "unsupported client info property: " + name,
                    Map.of(name, ClientInfoStatus.REASON_UNKNOWN_PROPERTY));
        }
        if (closed) {
            throw new SQLClientInfoException("connection is closed", Map.of(name, ClientInfoStatus.REASON_UNKNOWN));
        }
        if (value == null) {
            return;
        }
        try {
            core.setApplicationName(value);
        } catch (RuntimeException e) {
            SQLClientInfoException failure = new SQLClientInfoException(
                    "could not set ApplicationName: " + e.getMessage(),
                    Map.of(name, ClientInfoStatus.REASON_VALUE_INVALID));
            failure.initCause(e);
            throw failure;
        }
    }

    @Override
    public void setClientInfo(Properties properties) throws SQLClientInfoException {
        if (properties == null) {
            return;
        }
        Map<String, ClientInfoStatus> failures = new HashMap<>();
        for (String name : properties.stringPropertyNames()) {
            if ("ApplicationName".equalsIgnoreCase(name)) {
                setClientInfo(name, properties.getProperty(name));
            } else {
                failures.put(name, ClientInfoStatus.REASON_UNKNOWN_PROPERTY);
            }
        }
        if (!failures.isEmpty()) {
            throw new SQLClientInfoException("unsupported client info properties: " + failures.keySet(), failures);
        }
    }

    @Override
    public String getClientInfo(String name) throws SQLException {
        checkOpen();
        return core.parameters().get("ApplicationName".equalsIgnoreCase(name) ? "application_name" : name);
    }

    @Override
    public Properties getClientInfo() throws SQLException {
        checkOpen();
        Properties properties = new Properties();
        String appName = core.parameters().get("application_name");
        if (appName != null) {
            properties.setProperty("ApplicationName", appName);
        }
        return properties;
    }

    // -- Network timeout / abort. --

    @Override
    public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
        if (milliseconds < 0) {
            throw new SQLException("network timeout must be >= 0");
        }
        checkOpen();
        this.networkTimeout = Duration.ofMillis(milliseconds);
        core.setNetworkTimeout(this.networkTimeout);
    }

    @Override
    public int getNetworkTimeout() throws SQLException {
        return (int) networkTimeout.toMillis();
    }

    @Override
    public void abort(Executor executor) throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        Runnable closeTask = () -> {
            try {
                core.close();
            } catch (RuntimeException ignored) {
                // abort is best-effort
            }
        };
        if (executor != null) {
            executor.execute(closeTask);
        } else {
            closeTask.run();
        }
    }

    // -- Wrapping. --

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        if (iface.isInstance(core)) {
            return iface.cast(core);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this) || iface.isInstance(core);
    }
}
