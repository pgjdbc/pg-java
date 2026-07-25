package org.postgresql;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Map;
import org.postgresql.copy.CopyManager;
import org.postgresql.largeobject.LargeObjectManager;
import org.postgresql.util.PGobject;

/**
 * The pgjdbc vendor extension interface (N4.3), signature-compatible with
 * {@code org.postgresql.PGConnection}. A pg-java connection obtained through the compat
 * {@link Driver} implements it, and {@code connection.unwrap(PGConnection.class)} returns it, so
 * ported pgjdbc code that reaches for the vendor API -- backend PID, COPY, large objects,
 * {@code LISTEN}/{@code NOTIFY}, parameter statuses -- works unchanged.
 *
 * <p>Supported today: {@link #getBackendPID()}, {@link #getCopyAPI()},
 * {@link #getLargeObjectAPI()}, {@link #getNotifications()} / {@link #getNotifications(int)},
 * {@link #createArrayOf(String, Object)}, {@link #getParameterStatuses()},
 * {@link #getParameterStatus(String)}, {@link #getAutosave()}, {@link #escapeIdentifier(String)} and
 * {@link #escapeLiteral(String)}. The remaining methods are declared for source compatibility
 * and throw until the corresponding core knob is wired: the ones whose pgjdbc signature declares
 * {@link java.sql.SQLException} throw {@link java.sql.SQLFeatureNotSupportedException}, and the rest
 * (which declare no checked exception, so a source-compatible signature cannot) throw
 * {@link UnsupportedOperationException}.
 */
public interface PGConnection {

    /** The process ID of the backend serving this connection ({@code pg_backend_pid()}). */
    int getBackendPID();

    /**
     * Returns the notifications received since the last call. On an otherwise idle connection this
     * issues a minimal round trip so the server flushes any pending {@code NOTIFY} messages; empty
     * if none are pending.
     */
    PGNotification[] getNotifications() throws SQLException;

    /**
     * Returns the notifications received since the last call, flushing pending server messages. The
     * {@code timeoutMillis} argument is accepted for pgjdbc source compatibility; delivery is
     * best-effort and does not block for the full timeout.
     */
    PGNotification[] getNotifications(int timeoutMillis) throws SQLException;

    /** The bulk-copy API bound to this connection. */
    CopyManager getCopyAPI() throws SQLException;

    /** The large-object API bound to this connection. */
    LargeObjectManager getLargeObjectAPI() throws SQLException;

    /**
     * Builds a SQL {@code ARRAY} of {@code typeName} elements. Accepts an {@code Object[]} or a
     * primitive array, matching pgjdbc's widened signature.
     */
    Array createArrayOf(String typeName, Object elements) throws SQLException;

    /** The server runtime parameters reported for this connection (a snapshot). */
    Map<String, String> getParameterStatuses();

    /** The reported value of a single server runtime parameter, or {@code null} if unset. */
    String getParameterStatus(String parameterName);

    // -- Declared for pgjdbc source compatibility; not yet supported. --

    /** @deprecated register a custom {@link PGobject} codec (not yet supported). */
    @Deprecated
    void addDataType(String type, String className);

    /** Register a custom {@link PGobject} codec (not yet supported). */
    void addDataType(String type, Class<? extends PGobject> klass);

    /**
     * Sets the connection-level prepare threshold new statements inherit. The pg-java driver's
     * actual server-side preparation is governed by the connection's prepared-statement cache (the
     * {@code prepareThreshold} connection property); this setter adjusts what new
     * {@link PGStatement} wrappers report, matching pgjdbc's source contract.
     */
    void setPrepareThreshold(int threshold);

    int getPrepareThreshold();

    /** Sets the fetch size applied to statements subsequently created by this connection. */
    void setDefaultFetchSize(int fetchSize) throws SQLException;

    int getDefaultFetchSize();

    /** The query mode requested via the {@code preferQueryMode} connection property. */
    org.postgresql.jdbc.PreferQueryMode getPreferQueryMode();

    /** Adaptive fetch sizing is not implemented by the pg-java driver; always throws. */
    void setAdaptiveFetch(boolean adaptiveFetch);

    /** Adaptive fetch sizing is not implemented by the pg-java driver; always {@code false}. */
    boolean getAdaptiveFetch();

    String escapeIdentifier(String identifier) throws SQLException;

    String escapeLiteral(String literal) throws SQLException;

    /**
     * The savepoint auto-management mode in force for this connection, from the {@code autosave}
     * connection property (default {@link org.postgresql.jdbc.AutoSave#NEVER}).
     *
     * <p>pgjdbc's {@code CONSERVATIVE} has no separate implementation here: the property mapping
     * treats it as {@code ALWAYS} (a savepoint around every statement), so a connection configured
     * {@code autosave=conservative} reports {@code ALWAYS} -- the mode it is actually running.
     */
    org.postgresql.jdbc.AutoSave getAutosave();

    /**
     * Changes the savepoint auto-management mode. Not supported: the mode is fixed at connect time
     * and the statement path reads it on every execute, so a live setter is a core change rather
     * than a field write. Setting the mode the connection already has is accepted as a no-op, since
     * ported code often "restores" the current value.
     */
    void setAutosave(org.postgresql.jdbc.AutoSave autoSave);

    /** Cancels the query currently running on this connection (not yet supported). */
    void cancelQuery() throws SQLException;
}
