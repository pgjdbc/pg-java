package org.postgresql.client.jdbc;

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgPipeline;
import org.postgresql.client.core.PgPipelineStatement;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.ResultSummary;
import org.postgresql.client.core.Row;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.core.ScrollableResultStream;

/**
 * A JDBC {@link Statement} over the core connection (C23.6).
 *
 * <p>Runs literal SQL through the core simple-query path, exposing a single result: a
 * {@link PgResultSet} for row-returning statements, or an update count for commands. JDBC escape
 * syntax is expanded by the {@link SqlParser} (placeholders are left untouched, since a plain
 * statement has no parameters). Multiple result sets from a multi-statement simple query are not
 * surfaced individually in this first cut; only the first result is exposed.
 */
public class PgStatement implements Statement {

    final PgConnection connection;
    final org.postgresql.client.core.PgConnection core;
    private final int resultSetType;
    private final int resultSetConcurrency;

    private boolean escapeProcessing = true;
    private boolean closed;
    private boolean poolable;
    private int fetchSize;
    private int maxRows;
    private int maxFieldSize;
    // The per-statement timeout as a Duration so an execute in a tight loop does not rebuild it
    // every call; null means no per-statement limit. getQueryTimeout derives its seconds from this
    // single field (it is always built from whole seconds). (cleanup-001 J16)
    private java.time.Duration queryTimeout;
    private int fetchDirection = ResultSet.FETCH_FORWARD;

    PgResultSet currentResultSet;
    long updateCount = -1;

    /**
     * The results after the current one, for a multi-statement {@code execute} (N3.8). A simple
     * query runs every statement in the string, so one execute can produce several results; they are
     * buffered up front, as pgjdbc does, so the connection returns to idle and {@code getMoreResults}
     * walks them without holding the protocol cycle open (the ADR-0005 JDBC amendment).
     */
    private final java.util.Deque<LaterResult> laterResults = new java.util.ArrayDeque<>();

    /** A buffered result waiting behind the current one: rows, or an update count when {@code null}. */
    private record LaterResult(PgResultSet resultSet, long updateCount) {}

    PgResultSet generatedKeys;
    boolean keysCaptureActive;

    // Statement warnings are scoped to executions of this statement (N1.21): notices at indexes
    // below warningsBase in the connection's chain belong to earlier work, not to this statement.
    private int warningsBase;
    // While a batch runs, per-entry executes must not re-mark, or getWarnings after the batch
    // would report only the last entry's notices.
    boolean batchExecuting;

    PgStatement(PgConnection connection, int resultSetType, int resultSetConcurrency) {
        this.connection = connection;
        this.core = connection.core();
        this.resultSetType = resultSetType;
        this.resultSetConcurrency = resultSetConcurrency;
    }

    void checkOpen() throws SQLException {
        if (closed) {
            throw new SQLException("statement is closed");
        }
        connection.checkOpen();
    }

    /** Marks an execution start: notices raised before it are no longer this statement's (N1.21). */
    final void markExecutionStart() {
        if (!batchExecuting) {
            warningsBase = core.warningCount();
        }
    }

    /** Applies escape processing (but never placeholder replacement) to literal statement SQL. */
    private String rewrite(String sql) {
        return escapeProcessing ? SqlParser.parse(sql, true, false).nativeSql() : sql;
    }

    // -- Execution. --

    @Override
    public ResultSet executeQuery(String sql) throws SQLException {
        if (!execute(sql)) {
            updateCount = -1;
            throw new SQLException("executeQuery called with a statement that does not return a result set");
        }
        return currentResultSet;
    }

    @Override
    public int executeUpdate(String sql) throws SQLException {
        return (int) executeLargeUpdate(sql);
    }

    @Override
    public long executeLargeUpdate(String sql) throws SQLException {
        rejectResultSet(execute(sql));
        return updateCount;
    }

    /**
     * Enforces the JDBC rule that an {@code executeUpdate} must not return rows: if the statement
     * produced a result set, close it and fail with SQLState {@code 0100E} ("a result was returned when
     * none was expected"), matching pgjdbc. An {@code executeUpdate} that requested generated keys does
     * not reach here for its RETURNING rows -- those are captured as generated keys, not a result set.
     */
    private void rejectResultSet(boolean resultSetReturned) throws SQLException {
        if (resultSetReturned) {
            closeCurrentResult();
            throw new SQLException("A result was returned when none was expected.", "0100E");
        }
    }

    @Override
    public boolean execute(String sql) throws SQLException {
        return doExecute(sql, false, null);
    }

    /**
     * The 1-based table ordinals a generated-keys request named, or null when it named none
     * (N3.10). Set for the duration of one execution and read by {@link #bufferKeys}.
     */
    private int[] keyIndexes;

    /**
     * Pins the generated-key ordinals for this statement's whole life, for the prepared path where
     * {@code prepareStatement(sql, int[])} fixes them once instead of per execution.
     */
    final void narrowGeneratedKeysTo(int[] columnIndexes) {
        this.keyIndexes = columnIndexes.clone();
    }

    /** Runs literal SQL, optionally appending a {@code RETURNING} clause to capture generated keys. */
    private boolean doExecute(String sql, boolean generatedKeysRequested, String[] keyColumns) throws SQLException {
        checkOpen();
        closeCurrentResult();
        markExecutionStart();
        generatedKeys = null;
        updateCount = -1;
        try {
            // rewrite() runs escape processing, which rejects an unsupported escape; keep it inside the
            // wrap so that surfaces as a SQLException instead of an IllegalArgumentException (F8).
            String native_ = rewrite(sql);
            keysCaptureActive = false;
            if (generatedKeysRequested) {
                String withReturning = appendReturning(native_, keyColumns);
                keysCaptureActive = !withReturning.equals(native_) || SqlParser.containsKeyword(native_, "returning");
                native_ = withReturning;
            }
            applyQueryTimeout();
            return consume(core.execute(native_));
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        } finally {
            clearQueryTimeout();
        }
    }

    /** Applies this statement's query timeout to core before an execute (0 = no per-statement limit). */
    protected void applyQueryTimeout() {
        core.setQueryTimeout(queryTimeout);
    }

    /**
     * Clears the timeout {@link #applyQueryTimeout} set, once the execute has armed its timer. The
     * setting is connection-wide in core, so left in place it also timed out work no statement asked
     * to bound: commits, metadata queries, type lookups and the like.
     */
    protected void clearQueryTimeout() {
        core.setQueryTimeout(null);
    }

    /** Inspects a freshly opened stream: a row result becomes the current ResultSet, else an update. */
    protected boolean consume(PgResultStream stream) throws SQLException {
        if (keysCaptureActive && stream.metadata().columnCount() > 0) {
            generatedKeys = bufferKeys(stream);
            return false; // an INSERT ... RETURNING is reported as an update with keys on the side
        }
        if (stream.metadata().columnCount() > 0 && !shouldMaterialize()) {
            currentResultSet = new PgResultSet(this, stream);
            currentResultSet.setMaxRows(maxRows);
            currentResultSet.setFetchSize(fetchSize);
            currentResultSet.setMaxFieldSize(maxFieldSize);
            // A live stream keeps the connection busy; the connection closes it at a transaction
            // boundary (commit/rollback/autocommit change), per JDBC cursor rules. Streaming exposes
            // one result: it is opt-in (fetchSize > 0, forward-only, autocommit off) and cursor mode
            // in pgjdbc is likewise single-result, so a multi-statement query there yields the first.
            connection.trackStreamingResult(currentResultSet);
            updateCount = -1;
            return true;
        }
        boolean hasRows = adopt(bufferResult(stream));
        // A simple query runs every statement in the string, so one execute can produce several
        // results; buffering the rest now closes the protocol cycle and leaves the connection idle.
        while (stream.nextResult()) {
            laterResults.add(bufferResult(stream));
        }
        stream.close();
        return hasRows;
    }

    /** Buffers the stream's current result, leaving the stream open for any that follow. */
    private LaterResult bufferResult(PgResultStream stream) throws SQLException {
        if (stream.metadata().columnCount() == 0) {
            ResultSummary summary = stream.summary();
            return new LaterResult(null, summary != null ? summary.affectedRowsOrElse(0L) : 0L);
        }
        // An updatable result set edits a decoded in-memory copy, so it buffers decoded Object[]
        // rows; every read-only result buffers raw column bytes and decodes lazily through the core
        // codec path, matching the streaming path's value fidelity and never decoding a column the
        // caller does not read (analysis-013 F1/F2/F13).
        PgResultStream buffered = resultSetConcurrency == ResultSet.CONCUR_UPDATABLE
                ? MaterializedResultStream.drainResult(stream, maxRows)
                : ScrollableResultStream.bufferingResult(stream, core, maxRows);
        PgResultSet resultSet = new PgResultSet(this, buffered, resultSetType, resultSetConcurrency);
        resultSet.setMaxFieldSize(maxFieldSize);
        return new LaterResult(resultSet, -1);
    }

    /** Makes a buffered result the current one, reporting whether it has rows. */
    private boolean adopt(LaterResult result) {
        currentResultSet = result.resultSet();
        updateCount = result.updateCount();
        return currentResultSet != null;
    }

    /**
     * Whether the result buffers at execute time instead of streaming (the ADR-0005 JDBC
     * amendment). Scroll-insensitive and updatable result sets buffer because the cursor must move
     * freely and edits apply against an in-memory copy. The default forward-only case (fetchSize 0)
     * buffers too: draining returns the connection to idle immediately, so result sets from
     * different statements on one connection can be read interleaved -- the model the JDBC spec
     * prescribes and what applications written against pgjdbc rely on, since pgjdbc reads the whole
     * result up front unless a nonzero fetch size opts into portal streaming. Streaming also
     * requires autocommit OFF: a portal is closed at transaction end, so under autocommit there is
     * no transaction to bound the cursor, and holding it open pins the connection busy. pgjdbc uses
     * cursor mode only when autocommit is off (plus forward-only + fetchSize>0); matching that
     * keeps fetchSize a harmless hint under autocommit rather than a "connection is busy" trap
     * (analysis-013 F9).
     */
    private boolean shouldMaterialize() throws SQLException {
        return resultSetType != ResultSet.TYPE_FORWARD_ONLY
                || resultSetConcurrency == ResultSet.CONCUR_UPDATABLE
                || fetchSize == 0
                || connection.getAutoCommit();
    }

    /** Drains a {@code RETURNING} result into an in-memory key result set and records the row count. */
    private PgResultSet bufferKeys(PgResultStream stream) throws SQLException {
        RowMetadata metadata = stream.metadata();
        int columns = metadata.columnCount();
        List<Object[]> rows = new ArrayList<>();
        while (stream.next()) {
            Row row = stream.currentRow();
            Object[] values = new Object[columns];
            for (int c = 0; c < columns; c++) {
                values[c] = row.getObject(c + 1);
            }
            rows.add(values);
        }
        ResultSummary summary = stream.summary();
        updateCount = summary != null ? summary.affectedRowsOrElse(rows.size()) : rows.size();
        stream.close();
        currentResultSet = null;
        if (keyIndexes != null) {
            int[] zeroBased = resolveKeyIndexes(keyIndexes, columns);
            return new PgResultSet(
                    this,
                    new MaterializedResultStream(
                            new ProjectedRowMetadata(metadata, zeroBased),
                            ProjectedRowMetadata.project(rows, zeroBased)));
        }
        return new PgResultSet(this, new MaterializedResultStream(metadata, rows));
    }

    /**
     * Turns the caller's 1-based table ordinals into 0-based positions in the {@code RETURNING *}
     * result. {@code RETURNING *} yields the table's columns in the order the table declares them
     * (dropped ones excluded, exactly as a user counts them), so ordinal n is position n - 1.
     *
     * <p>That equality is what makes this work at all, and it is why the JDBC spec's
     * "column indexes in the table" can be honored without a catalog round trip. It holds for the
     * statements the API is meant for -- an INSERT into one table -- and not for a statement that
     * already carries its own RETURNING list, where the ordinals are the caller's to define.
     * pgjdbc declines the whole feature ({@code 0A000}); narrowing is more useful than refusing,
     * so long as the assumption is stated.
     */
    private static int[] resolveKeyIndexes(int[] requested, int available) throws SQLException {
        int[] zeroBased = new int[requested.length];
        for (int i = 0; i < requested.length; i++) {
            int ordinal = requested[i];
            if (ordinal < 1 || ordinal > available) {
                throw new SQLException("generated-key column index " + ordinal + " is out of range; the statement"
                        + " returns " + available + " column" + (available == 1 ? "" : "s"));
            }
            zeroBased[i] = ordinal - 1;
        }
        return zeroBased;
    }

    @Override
    public boolean execute(String sql, int autoGeneratedKeys) throws SQLException {
        return doExecute(sql, autoGeneratedKeys == RETURN_GENERATED_KEYS, null);
    }

    @Override
    public boolean execute(String sql, int[] columnIndexes) throws SQLException {
        return executeWithKeyIndexes(sql, columnIndexes);
    }

    /**
     * Runs {@code sql} capturing only the generated-key columns at the given table ordinals
     * (N3.10). An empty or absent array means no keys are wanted, which is a plain execute.
     */
    private boolean executeWithKeyIndexes(String sql, int[] columnIndexes) throws SQLException {
        if (columnIndexes == null || columnIndexes.length == 0) {
            return doExecute(sql, false, null);
        }
        keyIndexes = columnIndexes.clone();
        try {
            return doExecute(sql, true, null); // RETURNING *, narrowed to the ordinals in bufferKeys
        } finally {
            keyIndexes = null;
        }
    }

    @Override
    public boolean execute(String sql, String[] columnNames) throws SQLException {
        return doExecute(sql, true, columnNames);
    }

    @Override
    public int executeUpdate(String sql, int autoGeneratedKeys) throws SQLException {
        return (int) executeLargeUpdate(sql, autoGeneratedKeys);
    }

    @Override
    public int executeUpdate(String sql, int[] columnIndexes) throws SQLException {
        return (int) executeLargeUpdate(sql, columnIndexes);
    }

    @Override
    public int executeUpdate(String sql, String[] columnNames) throws SQLException {
        return (int) executeLargeUpdate(sql, columnNames);
    }

    @Override
    public long executeLargeUpdate(String sql, int autoGeneratedKeys) throws SQLException {
        rejectResultSet(doExecute(sql, autoGeneratedKeys == RETURN_GENERATED_KEYS, null));
        return updateCount;
    }

    @Override
    public long executeLargeUpdate(String sql, int[] columnIndexes) throws SQLException {
        rejectResultSet(executeWithKeyIndexes(sql, columnIndexes));
        return updateCount;
    }

    @Override
    public long executeLargeUpdate(String sql, String[] columnNames) throws SQLException {
        rejectResultSet(doExecute(sql, true, columnNames));
        return updateCount;
    }

    @Override
    public ResultSet getGeneratedKeys() throws SQLException {
        checkOpen();
        return generatedKeys != null
                ? generatedKeys
                : new PgResultSet(
                        this, new MaterializedResultStream(MaterializedResultStream.EMPTY_METADATA, List.of()));
    }

    /** Appends a {@code RETURNING} clause to a DML statement that lacks one, for generated keys. */
    static String appendReturning(String sql, String[] keyColumns) {
        // Detect the command via the lexer so a leading comment, or a keyword hidden inside a string
        // literal or comment, cannot fool DML/RETURNING detection.
        String first = SqlParser.firstKeyword(sql);
        boolean dml =
                first.equals("insert") || first.equals("update") || first.equals("delete") || first.equals("merge");
        // A WITH statement supports RETURNING only when it is data-modifying (a WITH ... INSERT/
        // UPDATE/DELETE/MERGE); appending RETURNING to a plain WITH ... SELECT is a syntax error.
        if (first.equals("with")
                && (SqlParser.containsKeyword(sql, "insert")
                        || SqlParser.containsKeyword(sql, "update")
                        || SqlParser.containsKeyword(sql, "delete")
                        || SqlParser.containsKeyword(sql, "merge"))) {
            dml = true;
        }
        if (!dml || SqlParser.containsKeyword(sql, "returning")) {
            return sql;
        }
        // Splice RETURNING in via the lexer so it lands before a trailing statement terminator AND
        // before any trailing line/block comment (a "-- ..." comment would otherwise swallow it),
        // keeping "INSERT ... ;", "INSERT ... -- c", and "INSERT ...; -- c" all valid (N1.12 F2).
        int end = SqlParser.endOfFirstStatement(sql);
        return sql.substring(0, end) + " RETURNING " + keyColumnList(keyColumns) + sql.substring(end);
    }

    /** Builds the {@code RETURNING} column list: {@code *} for no explicit columns, else quoted names. */
    private static String keyColumnList(String[] keyColumns) {
        if (keyColumns == null || keyColumns.length == 0) {
            return "*";
        }
        StringBuilder columns = new StringBuilder();
        for (int i = 0; i < keyColumns.length; i++) {
            if (i > 0) {
                columns.append(", ");
            }
            columns.append('"').append(keyColumns[i].replace("\"", "\"\"")).append('"');
        }
        return columns.toString();
    }

    /** Whether the SQL already carries a {@code RETURNING} clause. */
    static boolean hasReturning(String sql) {
        return SqlParser.containsKeyword(sql, "returning");
    }

    // -- Result navigation. --

    @Override
    public ResultSet getResultSet() throws SQLException {
        checkOpen();
        return currentResultSet;
    }

    @Override
    public int getUpdateCount() throws SQLException {
        checkOpen();
        return (int) updateCount;
    }

    @Override
    public long getLargeUpdateCount() throws SQLException {
        checkOpen();
        return updateCount;
    }

    @Override
    public boolean getMoreResults() throws SQLException {
        return getMoreResults(CLOSE_CURRENT_RESULT);
    }

    @Override
    public boolean getMoreResults(int current) throws SQLException {
        checkOpen();
        if (current != KEEP_CURRENT_RESULT && currentResultSet != null) {
            currentResultSet.close();
        }
        currentResultSet = null;
        updateCount = -1;
        LaterResult next = laterResults.poll();
        return next != null && adopt(next);
    }

    void closeCurrentResult() throws SQLException {
        if (currentResultSet != null) {
            currentResultSet.close();
            currentResultSet = null;
        }
        for (LaterResult later = laterResults.poll(); later != null; later = laterResults.poll()) {
            if (later.resultSet() != null) {
                later.resultSet().close();
            }
        }
        // The generated-keys result set is owned by the statement too, so closing the statement (or
        // starting the next execution) closes it -- a held getGeneratedKeys() result set then reports
        // closed, matching pgjdbc.
        if (generatedKeys != null) {
            generatedKeys.close();
            generatedKeys = null;
        }
    }

    // -- Batch (non-pipelined: each entry runs as its own statement, C23.13). --

    private final List<String> sqlBatch = new ArrayList<>();

    @Override
    public void addBatch(String sql) throws SQLException {
        checkOpen();
        sqlBatch.add(sql);
    }

    @Override
    public void clearBatch() throws SQLException {
        checkOpen();
        sqlBatch.clear();
    }

    @Override
    public int[] executeBatch() throws SQLException {
        long[] counts = executeLargeBatch();
        int[] result = new int[counts.length];
        for (int i = 0; i < counts.length; i++) {
            result[i] = (int) counts[i];
        }
        return result;
    }

    /**
     * Entries per pipelined statement-batch window (ADR-0019): each window is queued with one
     * trailing Sync, so it runs as one implicit transaction and one round trip; the next window is
     * queued only after this one's results were read, so nothing past a failing window ever runs.
     */
    private static final int STATEMENT_BATCH_WINDOW = 128;

    @Override
    public long[] executeLargeBatch() throws SQLException {
        checkOpen();
        closeCurrentResult();
        markExecutionStart();
        generatedKeys = null;
        updateCount = -1;
        try {
            if (sqlBatch.isEmpty()) {
                return new long[0];
            }
            if (!core.supportsPipeline()) {
                // The SIMPLE query mode has no extended-query messages to pipeline, so the batch
                // runs on the legacy per-entry simple-query loop -- skip the native-SQL pre-parse
                // entirely (that path re-parses each entry as it executes it).
                return sequentialLargeBatch();
            }
            List<String> nativeSqls = new ArrayList<>(sqlBatch.size());
            for (String sql : sqlBatch) {
                ParsedSql parsed = SqlParser.parse(sql, escapeProcessing, false);
                if (parsed.multiStatement()) {
                    // A multi-statement entry cannot Parse over the extended protocol; keep the
                    // whole batch on the per-entry loop. Stop pre-parsing here -- the sequential
                    // path re-parses, so the work done so far would be discarded anyway.
                    return sequentialLargeBatch();
                }
                nativeSqls.add(parsed.nativeSql());
            }
            return pipelinedLargeBatch(nativeSqls);
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        } finally {
            // The batch never survives an execute attempt (JDBC): a caller that catches the
            // BatchUpdateException and retries must not re-run the already-executed entries.
            sqlBatch.clear();
        }
    }

    /**
     * The pipelined statement batch (ADR-0019): entries stream in windows of
     * {@link #STATEMENT_BATCH_WINDOW}, each window one Sync section -- an implicit transaction and
     * one round trip -- read fully before the next window is queued, so nothing after a failing
     * window ever runs. Failure contract by cause:
     *
     * <ul>
     *   <li>A server error rolls the whole window back with its implicit transaction (matching the
     *       prepared-statement batch's chunk-atomic N5.2 semantics), so the
     *       {@link BatchUpdateException} carries only the counts of prior, fully-committed windows.
     *   <li>A row-returning entry is tolerated, matching pgjdbc: its rows are read and discarded and
     *       it reports an update count of 0 (pgjdbc-suite BatchExecuteTest.testSelectInBatch). JDBC
     *       permits a driver to reject result-set entries, but the drop-in target does not, and code
     *       written against pgjdbc batches SELECTs.
     * </ul>
     */
    private long[] pipelinedLargeBatch(List<String> nativeSqls) throws SQLException {
        applyQueryTimeout();
        try {
            return pipelinedLargeBatchWindows(nativeSqls);
        } finally {
            clearQueryTimeout();
        }
    }

    private long[] pipelinedLargeBatchWindows(List<String> nativeSqls) throws SQLException {
        long[] counts = new long[nativeSqls.size()];
        try (PgPipeline pipeline = core.pipeline()) {
            int done = 0;
            while (done < counts.length) {
                int windowEnd = Math.min(done + STATEMENT_BATCH_WINDOW, counts.length);
                PgPipelineStatement[] handles = new PgPipelineStatement[windowEnd - done];
                for (int i = done; i < windowEnd; i++) {
                    handles[i - done] = pipeline.queue(nativeSqls.get(i));
                }
                pipeline.sync();
                // Read every handle in the window before deciding its outcome: a server error
                // anywhere in the window rolled it back (its effects, and any earlier entry's, are
                // gone).
                PgException serverError = null;
                for (int i = done; i < windowEnd; i++) {
                    try (PgResultStream rs = handles[i - done].results()) {
                        if (rs.metadata().columnCount() > 0) {
                            // A row-returning entry: discard its rows and report 0 (pgjdbc
                            // tolerance, above). Draining inside the try matters -- the statement
                            // can still fail mid-execute (e.g. division by zero after its
                            // RowDescription), and that error, which rolled the window back, must
                            // surface as the window's server error rather than vanish in close().
                            counts[i] = 0L;
                            while (rs.next()) {
                                // discard rows; only the terminal status matters
                            }
                        } else {
                            ResultSummary summary = rs.summary();
                            counts[i] = summary != null ? summary.affectedRowsOrElse(0L) : 0L;
                        }
                    } catch (PgException e) {
                        // The first server error rolled the window back; later entries read as
                        // skipped (their throws are redundant, so keep only the first).
                        if (serverError == null) {
                            serverError = e;
                        }
                    }
                }
                if (serverError != null) {
                    // Window-atomic: the failing window rolled back, so only prior windows' counts
                    // are truthful -- the in-window counts collected above are discarded. Route the
                    // message through the standard wrap so it matches the non-batch form (server
                    // detail/hint folded in; a compat factory's format honored).
                    SQLException wrapped = PgSqlExceptions.wrap(serverError);
                    throw batchFailure(
                            wrapped.getMessage(),
                            wrapped.getSQLState(),
                            failedBatchCounts(counts, done, counts.length),
                            serverError);
                }
                try {
                    // The window's entries all reported CommandComplete, but its implicit COMMIT
                    // runs at the Sync placed above; a commit-time error (e.g. a DEFERRABLE INITIALLY
                    // DEFERRED constraint) rolls the window back after the entries looked successful.
                    // Confirm the commit before trusting these counts, so the window stays atomic.
                    pipeline.completeSection();
                } catch (PgException e) {
                    // The window rolled back at COMMIT; only prior windows' counts are truthful.
                    SQLException wrapped = PgSqlExceptions.wrap(e);
                    throw batchFailure(
                            wrapped.getMessage(),
                            wrapped.getSQLState(),
                            failedBatchCounts(counts, done, counts.length),
                            e);
                }
                done = windowEnd;
            }
            return counts;
        }
    }

    /** The legacy per-entry loop, kept for entries the extended protocol cannot Parse. */
    private long[] sequentialLargeBatch() throws SQLException {
        long[] counts = new long[sqlBatch.size()];
        batchExecuting = true;
        try {
            for (int i = 0; i < sqlBatch.size(); i++) {
                try {
                    if (execute(sqlBatch.get(i))) {
                        // A row-returning entry: tolerated as in the pipelined path (pgjdbc
                        // parity) -- its rows are discarded and it reports 0.
                        closeCurrentResult();
                        counts[i] = 0L;
                    } else {
                        counts[i] = updateCount;
                    }
                } catch (SQLException e) {
                    throw batchFailure(e.getMessage(), e.getSQLState(), failedBatchCounts(counts, i, counts.length), e);
                }
            }
        } finally {
            batchExecuting = false;
        }
        return counts;
    }

    /** Builds a {@link BatchUpdateException} carrying the counts of the entries that succeeded. */
    static BatchUpdateException batchFailure(String message, String sqlState, long[] counts, Throwable cause) {
        return new BatchUpdateException(message, sqlState, 0, counts, cause);
    }

    /**
     * The full-length update-count array a failed batch reports (JDBC contract): {@code totalSize}
     * entries, of which the first {@code committed} carry their real counts (from {@code counts})
     * and the rest -- the failing entry and everything after it -- are {@link Statement#EXECUTE_FAILED}.
     *
     * <p>A batch runs in windows/chunks, each an implicit transaction, so only committed windows
     * count. That prefix is durable only under autocommit: inside an explicit transaction nothing is
     * committed until the caller's later {@code commit()} (which, after a server error, rolls the
     * aborted transaction back), so a failed batch reports every entry failed. This mirrors pgjdbc's
     * {@code BatchResultHandler}, which advances its committed boundary only when autocommit is on.
     */
    long[] failedBatchCounts(long[] counts, int committed, int totalSize) throws SQLException {
        int boundary = batchProgressIsDurable() ? committed : 0;
        long[] out = new long[totalSize];
        Arrays.fill(out, Statement.EXECUTE_FAILED);
        System.arraycopy(counts, 0, out, 0, boundary);
        return out;
    }

    /**
     * Whether the windows of a failed batch that already synced stay committed: under autocommit, and
     * not inside a transaction block the caller opened with BEGIN, whose failure rolls them back.
     */
    boolean batchProgressIsDurable() throws SQLException {
        return connection.getAutoCommit() && !core.inTransaction();
    }

    /**
     * A full-length update-count array whose first {@code kept} entries carry their real counts (from
     * {@code counts}) and the rest are {@link Statement#EXECUTE_FAILED}. Used when a batch entry
     * returns a result set: a client-side JDBC violation that does not abort the server transaction,
     * so the entries that already ran are durable regardless of autocommit.
     */
    static long[] padFailedCounts(long[] counts, int kept, int totalSize) {
        long[] out = new long[totalSize];
        Arrays.fill(out, Statement.EXECUTE_FAILED);
        System.arraycopy(counts, 0, out, 0, kept);
        return out;
    }

    // -- Configuration. --

    /**
     * Sets the fetch size hint. The default of 0 (unbounded) is the fast path: the driver runs one
     * {@code Execute} for the whole result and streams every row with no extra round trips. A
     * positive fetch size instead bounds client memory by reading the server portal in batches of
     * that many rows (an {@code Execute} + {@code Flush} round trip per batch, resumed on
     * {@code PortalSuspended}); it trades round trips for bounded memory and is not a speed
     * optimization. Prefer 0 unless the result is too large to hold in memory. A positive fetch
     * size generally needs an open transaction so the portal survives between batches.
     */
    @Override
    public void setFetchSize(int rows) throws SQLException {
        if (rows < 0) {
            throw new SQLException("fetch size must be >= 0");
        }
        this.fetchSize = rows;
    }

    @Override
    public int getFetchSize() {
        return fetchSize;
    }

    @Override
    public void setMaxRows(int max) throws SQLException {
        if (max < 0) {
            throw new SQLException("max rows must be >= 0");
        }
        this.maxRows = max;
    }

    @Override
    public int getMaxRows() {
        return maxRows;
    }

    @Override
    public void setLargeMaxRows(long max) throws SQLException {
        if (max < 0 || max > Integer.MAX_VALUE) {
            throw new SQLException("max rows out of range: " + max);
        }
        this.maxRows = (int) max;
    }

    @Override
    public long getLargeMaxRows() {
        return maxRows;
    }

    @Override
    public void setMaxFieldSize(int max) throws SQLException {
        if (max < 0) {
            throw new SQLException("max field size must be >= 0");
        }
        this.maxFieldSize = max;
    }

    @Override
    public int getMaxFieldSize() {
        return maxFieldSize;
    }

    @Override
    public void setQueryTimeout(int seconds) throws SQLException {
        if (seconds < 0) {
            throw new SQLException("query timeout must be >= 0");
        }
        this.queryTimeout = seconds > 0 ? java.time.Duration.ofSeconds(seconds) : null;
    }

    @Override
    public int getQueryTimeout() {
        return queryTimeout == null ? 0 : (int) queryTimeout.toSeconds();
    }

    @Override
    public void setEscapeProcessing(boolean enable) {
        this.escapeProcessing = enable;
    }

    @Override
    public void setFetchDirection(int direction) throws SQLException {
        if (direction != ResultSet.FETCH_FORWARD
                && direction != ResultSet.FETCH_REVERSE
                && direction != ResultSet.FETCH_UNKNOWN) {
            throw new SQLException("invalid fetch direction: " + direction);
        }
        this.fetchDirection = direction;
    }

    @Override
    public int getFetchDirection() {
        return fetchDirection;
    }

    @Override
    public int getResultSetType() {
        return resultSetType;
    }

    @Override
    public int getResultSetConcurrency() {
        return resultSetConcurrency;
    }

    @Override
    public int getResultSetHoldability() {
        return ResultSet.HOLD_CURSORS_OVER_COMMIT;
    }

    @Override
    public void setCursorName(String name) throws SQLException {
        throw new SQLFeatureNotSupportedException("named cursors are not supported");
    }

    @Override
    public void setPoolable(boolean poolable) {
        this.poolable = poolable;
    }

    @Override
    public boolean isPoolable() {
        return poolable;
    }

    @Override
    public void closeOnCompletion() {
        // not tracked; statements are closed explicitly
    }

    @Override
    public boolean isCloseOnCompletion() {
        return false;
    }

    // -- Lifecycle. --

    @Override
    public void cancel() throws SQLException {
        checkOpen();
        try {
            core.cancel();
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    @Override
    public void close() throws SQLException {
        if (closed) {
            return;
        }
        closed = true;
        closeCurrentResult();
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    @Override
    public Connection getConnection() {
        return connection;
    }

    @Override
    public SQLWarning getWarnings() throws SQLException {
        checkOpen();
        // Only the notices raised since this statement's last execution (or clearWarnings) --
        // per-statement scope, not the connection-wide chain (N1.21).
        // warningsSince, not warnings()+offset: the connection drops from the head of the chain if it
        // grows without being read, and only it knows how many went.
        return PgSqlExceptions.toWarningChain(core.warningsSince(warningsBase), 0);
    }

    @Override
    public void clearWarnings() throws SQLException {
        checkOpen();
        // Statement-local: hide the chain so far without clearing the connection-level warnings.
        warningsBase = core.warningCount();
    }

    // -- Wrapping. --

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
