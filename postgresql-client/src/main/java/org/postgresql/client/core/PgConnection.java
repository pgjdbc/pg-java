package org.postgresql.client.core;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;

/**
 * A single PostgreSQL connection and the primary entry point of the native API (ADR-0006).
 *
 * <p>A connection is single-threaded per logical use: the application must not share one across
 * threads concurrently (there is no built-in pool). It may be carried by a virtual thread
 * (ADR-0001). {@link #cancel()} is the deliberate exception -- it is safe from another thread,
 * because it runs out of band on its own side connection.
 *
 * <p><b>Connection-busy contract (ADR-0005):</b> {@code execute} returns an open
 * {@link PgResultStream} and the connection is busy until that stream is drained or
 * {@link PgResultStream#close() closed}; the next {@code execute} must wait until then.
 *
 * <p>Methods signal failure by throwing the unchecked {@code PgException} hierarchy (ADR-0007);
 * they are not declared here because the exceptions are unchecked.
 *
 * <p>This is the Stable surface per ADR-0020 section 6: the implementation ({@code CoreConnection})
 * is Internal, so a caller can invoke this contract and nothing else. What is deliberately absent is
 * as much of the design as what is present -- the protocol-typed accessors
 * ({@code backendKeyData()}, {@code transactionStatus()}) stay off it, because leaking
 * {@code org.postgresql.client.protocol} types into the core API would put the strict
 * {@code jdbc -> core -> protocol} layering (ADR-0002) on the public surface. {@link #inTransaction()}
 * and {@link #transactionStatusCode()} answer the same questions without the dependency.
 */
public interface PgConnection extends AutoCloseable {

    // -- Query execution. ------------------------------------------------------------------------

    /** Runs one or more statements via the simple query protocol. */
    PgResultStream execute(String sql);

    /** Runs a parameterized statement via the extended query protocol. */
    PgResultStream execute(String sql, List<?> parameters);

    /**
     * Runs a parameterized statement, fetching rows in batches of {@code fetchSize} ({@code 0} = all
     * at once) by resuming the portal (ADR-0005). A positive fetch size keeps result-set memory
     * bounded and generally needs an open transaction, so the portal survives between batches.
     */
    PgResultStream execute(String sql, List<?> parameters, int fetchSize);

    /**
     * Prepares a named server statement (ADR-0012), reusable across executes with no re-parse. Most
     * callers do not need this: a statement executed repeatedly is promoted automatically once it
     * passes {@code prepareThreshold}.
     */
    PgPreparedStatement prepare(String sql);

    /**
     * Prepares a named server statement declaring {@code declaredParameterOids} rather than letting
     * the server infer them, so a promoted statement's parameter typing matches the unnamed path.
     */
    PgPreparedStatement prepare(String sql, int[] declaredParameterOids);

    /**
     * Runs {@code sql} once per parameter set over a pipelined exchange, returning one update count
     * per set. Intended for row-count statements; any result rows fail the batch. Each window of up
     * to {@code window} items is one implicit transaction, so a failure preserves the update counts
     * of earlier, committed windows and reports them on the thrown {@code PgBatchException}.
     */
    long[] executeBatch(String sql, List<Object[]> parameterSets, int window);

    /**
     * Runs a small set of heterogeneous statements under a single {@code Sync} (ADR-0021): one
     * implicit transaction, one round trip, all-or-nothing. Returns the per-statement row counts.
     */
    long[] executeMultiStatementBatch(List<String> sqls, List<List<?>> parameterSets);

    /** Opens a protocol pipeline (ADR-0019): queue statements, read results in queue order. */
    PgPipeline pipeline();

    /**
     * Whether {@link #pipeline()} works here: true for every query mode that speaks the extended
     * protocol, false only for the simple protocol, which has nothing to pipeline.
     */
    boolean supportsPipeline();

    /** Sets the per-execute query timeout for the next execute; {@code null} clears it. */
    void setQueryTimeout(Duration timeout);

    // -- Transactions. ---------------------------------------------------------------------------

    /** Begins an explicit transaction (no effect on the wire until the next statement). */
    void begin();

    /** Commits the current transaction, if one is open. */
    void commit();

    /** Rolls back the current transaction, if one is open (also clears a failed state). */
    void rollback();

    boolean isAutoCommit();

    /** Turning autocommit off opens transactions lazily; turning it on commits any open one. */
    void setAutoCommit(boolean autoCommit);

    /** The isolation level applied to subsequently opened transactions, or {@code null} for default. */
    @Nullable
    IsolationLevel transactionIsolation();

    void setTransactionIsolation(IsolationLevel isolationLevel);

    boolean isReadOnly();

    /** Sets read-only mode for subsequently opened transactions. */
    void setReadOnly(boolean readOnly);

    /** Establishes a named savepoint in the current transaction. */
    void savepoint(String name);

    void rollbackToSavepoint(String name);

    void releaseSavepoint(String name);

    /** Whether the connection is inside a transaction block, open or failed. */
    boolean inTransaction();

    /**
     * The transaction status as its {@code ReadyForQuery} code: {@code 'I'} idle, {@code 'T'} in a
     * transaction block, {@code 'E'} in a failed one. A {@code char} rather than the protocol enum,
     * so callers need not depend on the protocol module (ADR-0002).
     */
    char transactionStatusCode();

    /** The savepoint auto-management mode, fixed at connect time from the {@code autosave} property. */
    Autosave autosave();

    // -- Session state. --------------------------------------------------------------------------

    /** Server run-time parameters, as {@code ParameterStatus} reports have updated them. */
    Map<String, String> parameters();

    /** Sets the session {@code search_path} (injection-safe) and tracks it for the statement cache. */
    /**
     * Sets the session {@code search_path} to a schema list, or resets it to the role and database
     * defaults when {@code searchPath} is null -- the default is not a value a client can name, so
     * there is nothing else null could mean.
     */
    void setSearchPath(@Nullable String searchPath);

    /** Sets the session {@code application_name} (injection-safe). */
    void setApplicationName(String applicationName);

    /** The session state resolved after authentication (encoding, datetimes, time zone). */
    SessionState sessionState();

    /** The server's feature capabilities, derived from its version and parameters (ADR-0004). */
    Capabilities capabilities();

    /** The protocol version negotiated for this connection (ADR-0004). */
    int negotiatedProtocolVersion();

    /** Applies a socket read timeout at runtime; {@code null}/zero means no timeout. */
    void setNetworkTimeout(Duration timeout);

    /**
     * Resets the session for reuse by an external pool: rolls back, runs {@code DISCARD ALL}, and
     * clears the driver's per-session caches. The driver ships no pool; this is the primitive one
     * needs.
     */
    void reset();

    // -- Notices and notifications. --------------------------------------------------------------

    /** The notices accumulated since the last {@link #clearWarnings()}. */
    List<PgNotice> warnings();

    /**
     * How many notices this connection has accumulated since the last {@link #clearWarnings()},
     * without building the list. Callers that only need to mark a position in the chain (the JDBC
     * per-statement warning scope) use this: it is O(1), where copying the chain to read its size is
     * O(notices) on every execute. It counts every notice received, including any the connection has
     * since dropped to stay bounded, so it is a stable position marker for {@link #warningsSince}.
     */
    int warningCount();

    /**
     * The notices received after position {@code count}, where {@code count} came from an earlier
     * {@link #warningCount()}. Equivalent to dropping the first {@code count} entries of
     * {@link #warnings()}, except that it stays correct when the connection has had to drop notices
     * from the head of a chain that grew without being read.
     */
    List<PgNotice> warningsSince(int count);

    void clearWarnings();

    /** Returns and clears the notifications received so far as a side effect of ordinary queries. */
    List<PgNotification> drainNotifications();

    /** Issues a minimal round trip so the server flushes pending notifications, then returns them. */
    List<PgNotification> pollNotifications();

    /**
     * Dedicates this connection to a background listener thread until {@link #stopListening()} or
     * {@link #close()}; the connection rejects queries while it listens. Do not interrupt the
     * returned thread -- interrupting a virtual thread blocked on socket I/O closes the socket.
     */
    Thread startNotificationListener(Consumer<PgNotification> handler);

    /** Stops the background listener and returns the connection to normal use; a no-op if none runs. */
    void stopListening();

    // -- COPY and large objects. -----------------------------------------------------------------

    /** Starts a {@code COPY ... FROM STDIN}; the connection is busy until the copy finishes or aborts. */
    PgCopyInStream copyIn(String sql);

    /** Starts a {@code COPY ... TO STDOUT}; the connection is busy until the stream is read or closed. */
    PgCopyOutStream copyOut(String sql);

    /** Creates a large object and returns its OID. */
    long createLargeObject();

    /** Opens a large object; the handle is valid within the current transaction. */
    PgLargeObject openLargeObject(long oid, int mode);

    /** Deletes a large object by OID. */
    void unlinkLargeObject(long oid);

    // -- Types and codecs (the ADR-0011 SPI; Experimental types). --------------------------------

    /**
     * Registers an application-supplied codec on this connection. First registration wins, so a
     * codec for a built-in OID does not displace the built-in; register through
     * {@code PgConnectionConfig} to take precedence instead.
     *
     * <p>Takes an {@code Experimental} type: the codec SPI is not settled, so this method's
     * signature is not either, even though the connection contract around it is.
     */
    void registerCodec(Codec<?> codec);

    /**
     * Registers a codec <em>overriding</em> any built-in for the same OID or Java type. The pgjdbc
     * compatibility layer uses this at connect time to map built-ins onto their
     * {@code org.postgresql.*} shapes; it is not part of the general-purpose native API and exists
     * on this interface so the compat layer needs no privileged access to the implementation.
     */
    void registerCodecOverriding(Codec<?> codec);

    /**
     * Resolves a user-defined type OID (enum, domain, composite, or an array of one) to a codec by
     * querying the catalog and caching it. Requires the connection to be idle.
     */
    @Nullable
    Codec<?> resolveType(int oid);

    /** Drops every cache-registered user-type codec so the next resolve re-queries the catalog. */
    void invalidateTypes();

    /** A decode context reflecting the live session encoding and integer-datetimes setting. */
    CodecContext codecContext();

    /** This connection's codec registry: the built-ins plus anything registered on top. */
    CodecRegistry codecs();

    // -- Lifecycle and diagnostics. --------------------------------------------------------------

    /** The backend process ID serving this connection, or 0 if the server sent no key data. */
    int backendProcessId();

    /**
     * Requests cancellation of the query currently running on this connection. Sent out of band on a
     * fresh side connection, so it is safe to call from another thread while this one is blocked; the
     * cancelled query then fails with SQLSTATE 57014. A no-op when the connection is idle.
     */
    void cancel();

    /** Liveness check for an external pool: runs {@code SELECT 1}, false if it fails. */
    boolean isValid();

    /** Liveness check bounded by {@code timeout}, so a hung check returns false instead of blocking. */
    boolean isValid(Duration timeout);

    /** Whether this connection is encrypted with TLS. */
    boolean isTls();

    /** Whether the connection failed irrecoverably (socket or protocol) and must not be reused. */
    boolean isBroken();

    /** Whether the connection has not been closed. */
    boolean isOpen();

    @Override
    void close();
}
