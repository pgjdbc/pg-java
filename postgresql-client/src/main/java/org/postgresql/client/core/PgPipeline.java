package org.postgresql.client.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.core.internal.SqlStates;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.Bind;
import org.postgresql.client.protocol.message.BindComplete;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.Describe;
import org.postgresql.client.protocol.message.EmptyQueryResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.Execute;
import org.postgresql.client.protocol.message.Flush;
import org.postgresql.client.protocol.message.NoData;
import org.postgresql.client.protocol.message.Parse;
import org.postgresql.client.protocol.message.ParseComplete;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.RowDescription;
import org.postgresql.client.protocol.message.Sync;
import org.postgresql.client.protocol.message.TransactionStatus;

/**
 * A protocol pipeline over one connection (ADR-0019, C11.4/N6.4): queue extended-protocol
 * statements without waiting for their results, place explicit {@link #sync()} error boundaries,
 * and read results strictly in queue order. Blocking and virtual-thread friendly; there are no
 * futures (ADR-0001).
 *
 * <pre>{@code
 * try (PgPipeline p = connection.pipeline()) {
 *     PgPipelineStatement a = p.queue("insert into t (v) values ($1)", List.of(1));
 *     PgPipelineStatement b = p.queue("select v from t");
 *     p.sync();                                  // error boundary; commits in autocommit
 *     a.results().summary();                     // results resolve in queue order
 *     try (PgResultStream rs = b.results()) {
 *         while (rs.next()) { ... }
 *     }
 * }
 * }</pre>
 *
 * <p><strong>Memory model: pipelined results are buffered, not streamed.</strong> Unlike every
 * other result in this driver (the pull-stream contract, ADR-0005), a pipelined statement's rows
 * are materialized client-side into its handle's buffer, without bound, as responses are drained.
 * This is the deliberate ADR-0019 tradeoff that avoids the pipelining write-write deadlock:
 * fetch-size/portal suspension is not available in pipeline mode (libpq mandates unlimited
 * Executes there too). A pipeline of large SELECTs therefore holds all their rows in memory;
 * pipeline row-count statements and small lookups, and run row-heavy SELECTs as ordinary
 * streamed queries -- or read results between sections to bound what accumulates.
 *
 * <p>Each {@link #sync()} closes a <em>section</em>: in autocommit the section is one implicit
 * transaction, and on a server error the failing statement's read throws while every later
 * statement in the same section reads as skipped (the server discards them until the Sync); later
 * sections are unaffected. Inside an explicit transaction Syncs do not commit; the first error
 * aborts the transaction and every later section fails with 25P02 until the caller rolls back.
 * Every unit runs on the unnamed portal -- the server executes messages strictly in order, so
 * nothing collides in flight (libpq does the same). By default each distinct SQL is prepared once as
 * a named statement and reused for the pipeline's lifetime (Closed at {@link #close()}), so
 * interleaved statements re-plan once, not per statement; under the {@code UNNAMED_ONLY} query mode
 * or with server-prepare disabled ({@code prepareThreshold = 0}) the pipeline instead runs on the
 * unnamed statement (reused within a section), keeping it transaction-pooler friendly.
 *
 * <p>The connection is busy for the pipeline's whole lifetime; {@link #close()} drains every
 * outstanding response and releases it. Writes are windowed under a byte budget sized to kernel
 * socket buffers ({@link PipelinedExchange#PIPELINE_WINDOW_BYTE_BUDGET}): filling the window
 * flushes it and reads every outstanding response into the queued handles' buffers (rows
 * detached), so the client never writes unboundedly while responses back up -- the pipelining
 * deadlock. A pipeline that queues a row-heavy SELECT and keeps writing past the budget therefore
 * buffers that result in memory; prefer reading results between sections for row-heavy workloads
 * (ADR-0019).
 *
 * <p>Out of scope in this version (ADR-0019): fetch-size/portal suspension (every Execute is
 * unlimited, as libpq mandates in pipeline mode), COPY, multi-statement SQL strings, public
 * prepared-statement handles, sharing the named statements with the connection's server-prepared
 * cache across pipelines (they are Closed at pipeline end), and LISTEN-dedicated connections.
 */
public final class PgPipeline implements AutoCloseable {

    /** Bulk-bind Binds declare no result columns (rows are rejected anyway, A9-F1). */
    private static final int[] NO_RESULT_FORMATS = new int[0];

    private final CoreConnection connection;
    private final WireChannel channel;
    private final PipelinedExchange exchange;

    /** Queue-ordered pieces appended but not yet written to the socket. */
    private final ArrayDeque<Object> unflushed = new ArrayDeque<>();
    /** Queue-ordered pieces on the wire whose responses have not been fully consumed. */
    private final ArrayDeque<Object> inFlight = new ArrayDeque<>();
    /** Statement handles not yet consumed by a read, in queue order (FIFO auto-completion). */
    private final ArrayDeque<PipelineHandle> unread = new ArrayDeque<>();

    private int currentSection;
    /** The section whose first error is still unrecovered (no ReadyForQuery yet), or -1. */
    private int failedSection = -1;

    private @Nullable PgServerMessage failedSectionError;
    /**
     * A commit-time error that arrived at a Sync boundary (no statement in flight), pending until a
     * caller confirms the section via {@link #completeSection()}. Kept separate from
     * {@code failedSectionError} because the recovering ReadyForQuery clears that one immediately.
     */
    private @Nullable PgServerMessage pendingCommitError;

    private @Nullable TransactionStatus lastStatus;
    /** False once a flushed statement resolved after the last ReadyForQuery: close() must Sync. */
    private boolean atSyncBoundary = true;

    /**
     * SQL currently loaded into the unnamed prepared statement, or null. When the next {@link #queue}
     * targets the same SQL and type-OID profile within the current section, its Parse is skipped --
     * the server still holds the statement parsed, so it re-Binds instead of re-planning, exactly as
     * {@link CoreConnection#executeBatch} streams a run (A9-F2). Reset at every Sync boundary and by
     * {@link #queueBatch}: a Parse only survives until the next Parse or session end, and reuse
     * across a Sync is unsafe -- a Parse that failed in an earlier section never loaded the statement
     * (a failure only discards the rest of its own section), so a later section must re-Parse.
     */
    private @Nullable String unnamedSql;

    private int @Nullable [] unnamedOids;

    /**
     * When true, {@link #queue} prepares each distinct SQL as a <em>named</em> server statement and
     * reuses it for the pipeline's whole lifetime (across Syncs), instead of the unnamed-statement
     * within-section reuse. Enabled only when the query mode speaks named statements (not
     * {@code UNNAMED_ONLY}, which the pipeline still supports on the unnamed path for pooler
     * friendliness) and server-prepare is on ({@code prepareThreshold > 0}); this mirrors how single
     * executes decide to server-prepare, so a pooler that disabled either already opts out.
     */
    private final boolean namedCacheEnabled;

    /** SQL profile -> named statement, reused for the pipeline's lifetime when {@link #namedCacheEnabled}. */
    private final Map<String, Prepared> statementCache = new HashMap<>();
    /** Named statements whose Parse has been flushed to the server, for the piggybacked Close at close(). */
    private final List<String> sentNames = new ArrayList<>();
    /** Named statements whose first-sight Parse is buffered but not yet flushed (nothing to Close if dropped). */
    private final List<String> pendingNames = new ArrayList<>();

    private int statementCounter;

    private boolean closed;
    private @Nullable PipelineResultStream openStream;

    /** One Sync's expected ReadyForQuery; {@code section} is the section the Sync closes. */
    private record SyncPoint(int section) {}

    /** A named server statement cached for the pipeline's lifetime, with its row shape once known. */
    static final class Prepared {
        final String name;
        /** True once the statement's Describe response has been seen, so {@link #metadata} is set. */
        boolean shapeKnown;

        RowMetadata metadata = SimpleRowMetadata.EMPTY;
        boolean returnsRows;

        Prepared(String name) {
            this.name = name;
        }
    }

    /**
     * Cache key: the SQL text plus its declared parameter type-OID profile (A9-F2), flattened to a
     * string like the connection's prepared-statement cache key (the pipeline cache is per-pipeline
     * and its statements are Closed at close(), so unlike the connection's key it does not fold in
     * search_path).
     */
    private static String statementKey(String sql, int[] oids) {
        StringBuilder key = new StringBuilder(sql.length() + 16).append(sql).append('\0');
        for (int oid : oids) {
            key.append(oid).append(',');
        }
        return key.toString();
    }

    PgPipeline(CoreConnection connection) {
        this.connection = connection;
        this.channel = connection.channelForExecutor();
        this.exchange = new PipelinedExchange(connection, PipelinedExchange.PIPELINE_WINDOW_BYTE_BUDGET);
        this.namedCacheEnabled = connection.config().queryMode().allowsNamedStatements()
                && connection.config().prepareThreshold() > 0;
        exchange.beginWindow();
    }

    /**
     * Queues one parameterized statement (unnamed Parse/Bind/Describe/Execute appended to the
     * outbound window; nothing waits for the server) and returns its handle. Consecutive statements
     * in the same section that share the SQL and type-OID profile skip the redundant Parse and
     * re-Bind the already-parsed unnamed statement, so a section of identical statements re-plans
     * once, not per statement. Parameters encode write-through at queue time; an encoding failure
     * rolls back only this statement's bytes, so the pipeline stays usable. Composite parameters
     * resolve from the per-database type cache only (the busy connection cannot run a catalog
     * query); an unresolved composite falls back to the record literal exactly like a single execute
     * on a busy connection (C10.9).
     */
    public PgPipelineStatement queue(String sql, List<?> parameters) {
        requireUsable();
        if (failedSection == currentSection) {
            // The section already failed server-side: the server would discard this statement, so
            // resolve it as skipped without encoding or sending anything.
            CorePipelineStatement handle = new CorePipelineStatement(this, currentSection);
            handle.markSkipped(failedSectionError);
            unread.add(handle);
            return handle;
        }
        connection.invalidateCachesForSessionCommand(sql);
        ParameterEncoder.Deferred encoded = connection.encodeDeferred(parameters);
        CorePipelineStatement handle = new CorePipelineStatement(this, currentSection);
        int mark = channel.pendingBytes();
        if (namedCacheEnabled) {
            appendNamedStatement(sql, encoded, handle, mark);
        } else {
            appendUnnamedStatement(sql, encoded, mark);
        }
        unflushed.add(handle);
        unread.add(handle);
        maybeAutoFlush();
        return handle;
    }

    /**
     * Appends a statement on the <em>unnamed</em> server statement, skipping the Parse when the
     * unnamed statement already holds this SQL/profile within the current section (reset at each
     * Sync). The pooler-friendly path, used under {@code UNNAMED_ONLY} or when server-prepare is off.
     */
    private void appendUnnamedStatement(String sql, ParameterEncoder.Deferred encoded, int mark) {
        String priorSql = unnamedSql;
        int[] priorOids = unnamedOids;
        try {
            if (!(sql.equals(unnamedSql) && Arrays.equals(encoded.typeOids(), unnamedOids))) {
                // The unnamed statement does not already hold this SQL and profile (a different
                // statement, or the first in this section): parse it. Consecutive identical
                // statements in the same section then skip this Parse and re-Bind the still-parsed
                // statement -- the per-statement re-plan is the pipeline's main per-row cost.
                exchange.append(new Parse("", sql, encoded.typeOids()));
                unnamedSql = sql;
                unnamedOids = encoded.typeOids().clone();
            }
            exchange.append(new Bind(
                    "", "", encoded.parameterFormatCodes(), encoded.values(), connection.unknownColumnFormats()));
            exchange.append(Describe.UNNAMED_PORTAL);
            exchange.append(Execute.UNNAMED_UNLIMITED);
        } catch (RuntimeException encodeError) {
            // Write-through Bind: a codec that throws midway leaves partial bytes and an open
            // frame; drop exactly this statement's bytes (including any Parse appended just above)
            // and restore the loaded-statement marker so a later queue re-parses.
            channel.truncatePending(mark);
            unnamedSql = priorSql;
            unnamedOids = priorOids;
            throw encodeError;
        }
    }

    /**
     * Appends a statement on a <em>named</em> server statement cached for the pipeline's lifetime:
     * the first sight of a SQL/profile parses it under a fresh name; every later sight (in any
     * section) skips the Parse and re-Binds it, and -- once the statement's row shape has been seen
     * (the Describe-once path) -- skips the Describe too, reading rows against the cached metadata.
     * The named statements are Closed at {@link #close()}.
     */
    private void appendNamedStatement(
            String sql, ParameterEncoder.Deferred encoded, CorePipelineStatement handle, int mark) {
        String key = statementKey(sql, encoded.typeOids());
        Prepared cached = statementCache.get(key);
        boolean firstSight = cached == null;
        Prepared prepared = cached != null ? cached : new Prepared("pgpl_" + (++statementCounter));
        if (firstSight) {
            statementCache.put(key, prepared);
            pendingNames.add(prepared.name); // promoted to sentNames once flushed
        }
        handle.prepared = prepared;
        boolean describeSkipped = prepared.shapeKnown;
        try {
            if (firstSight) {
                exchange.append(new Parse(prepared.name, sql, encoded.typeOids()));
            }
            exchange.append(new Bind(
                    "",
                    prepared.name,
                    encoded.parameterFormatCodes(),
                    encoded.values(),
                    connection.unknownColumnFormats()));
            if (!describeSkipped) {
                exchange.append(Describe.UNNAMED_PORTAL);
            }
            exchange.append(Execute.UNNAMED_UNLIMITED);
        } catch (RuntimeException encodeError) {
            channel.truncatePending(mark);
            handle.prepared = null;
            if (firstSight) {
                // The Parse was rolled back with the bytes; the statement was never created, so drop
                // the entry entirely (nothing to Close later either).
                statementCache.values().remove(prepared);
                pendingNames.remove(prepared.name);
            }
            throw encodeError;
        }
        if (describeSkipped) {
            // No Describe was sent, so no RowDescription/NoData will arrive; seed the handle from the
            // cached shape so the reader decodes rows (or resolves a command) against it.
            handle.metadata = prepared.metadata;
            handle.ackConsumed = prepared.returnsRows;
        }
    }

    /** Queues a parameterless statement. */
    public PgPipelineStatement queue(String sql) {
        return queue(sql, List.of());
    }

    /**
     * Queues one statement bound over N parameter sets -- the bulk-bind form (ADR-0019): one
     * handle resolving to one update count per set, streamed with zero per-set allocation. Sets
     * whose declared type-OID profiles differ are split into consecutive runs, each parsed under
     * its own declared OIDs, exactly like {@link CoreConnection#executeBatch} (A9-F2). Rows are
     * discarded server-side ({@code Bind} declares no result columns) and row-returning sets fail
     * the unit. Composite parameters resolve strictly from the per-database type cache -- the busy
     * connection cannot run a catalog query -- so resolve composite types beforehand (for example
     * by running the statement once) or the queueing fails here, with nothing sent.
     *
     * <p>Commit boundaries are the caller's {@link #sync()} placement; unlike
     * {@code executeBatch}, no Sync is implied by the unit itself.
     */
    public PgPipelineBatch queueBatch(String sql, List<Object[]> parameterSets) {
        requireUsable();
        int totalSets = parameterSets.size();
        CorePipelineBatch handle = new CorePipelineBatch(this, currentSection, totalSets);
        if (failedSection == currentSection) {
            handle.markSkipped(failedSectionError);
            unread.add(handle);
            return handle;
        }
        if (totalSets == 0) {
            unread.add(handle); // zero chunks: already resolved; counts() returns an empty array
            return handle;
        }
        connection.invalidateCachesForSessionCommand(sql);
        // The bulk form re-parses the unnamed statement per run (its own SQL/profile), overwriting
        // whatever queue() last loaded; drop the reuse marker so a following queue() re-parses.
        forgetUnnamedStatement();
        int mark = channel.pendingBytes();
        boolean flushedMidBulk = false;
        try {
            ParameterEncoder.Deferred carried = connection.encodeDeferred(parameterSets.get(0));
            BulkPipelineChunk chunk = handle.newChunk();
            unflushed.add(chunk);
            unread.add(handle);
            int index = 0;
            while (carried != null) {
                int[] profile = carried.typeOids();
                exchange.append(new Parse("", sql, profile));
                boolean runEnded = false;
                while (!runEnded) {
                    exchange.append(
                            new Bind("", "", carried.parameterFormatCodes(), carried.values(), NO_RESULT_FORMATS));
                    exchange.append(Execute.UNNAMED_UNLIMITED);
                    chunk.addSet();
                    index++;
                    if (index >= totalSets) {
                        carried = null;
                        break;
                    }
                    carried = connection.encodeDeferred(parameterSets.get(index));
                    runEnded = !Arrays.equals(carried.typeOids(), profile);
                    if (runEnded || exchange.windowFull()) {
                        // Seal this chunk at a run boundary (the next run re-Parses) or a full
                        // window (flush + drain keeps the outbound buffer and the server's
                        // pending acks bounded; the unnamed statement stays parsed across a
                        // run's chunks, so no re-Parse happens mid-run).
                        if (!runEnded) {
                            flushOutbound();
                            drainAll();
                            flushedMidBulk = true;
                            if (handle.hasFailed()) {
                                // A flushed chunk failed (or was skipped) server-side during this
                                // drain: the server discarded the rest of the section and
                                // failSection's recovery Sync opened a fresh implicit transaction.
                                // Stop encoding so the remaining sets are not silently applied in
                                // that new transaction; counts() reports the completed prefix.
                                carried = null;
                                break;
                            }
                        }
                        chunk = handle.newChunk();
                        unflushed.add(chunk);
                    }
                }
            }
        } catch (RuntimeException encodeError) {
            // Queue-time atomicity (ADR-0019): drop this unit's unflushed bytes and pieces. After
            // a mid-bulk flush the outbound buffer holds only this unit's bytes (mark is stale);
            // otherwise roll back to the pre-bulk mark. Chunks already flushed have run
            // server-side, so -- like a mid-batch resolution failure in executeBatch
            // (analysis-011 F1) -- the completed prefix is reported, not silently dropped.
            channel.truncatePending(flushedMidBulk ? 0 : mark);
            unflushed.removeIf(piece -> piece instanceof BulkPipelineChunk chunk && chunk.parent() == handle);
            unread.remove(handle);
            if (!flushedMidBulk) {
                throw encodeError;
            }
            drainAll();
            String sqlState = encodeError instanceof PgException pg && pg.sqlState() != null
                    ? pg.sqlState()
                    : SqlStates.DATA_EXCEPTION;
            throw new PgBatchException(ServerErrors.client(sqlState, encodeError.getMessage()), handle.countedPrefix());
        }
        maybeAutoFlush();
        return handle;
    }

    /**
     * Appends a Sync, closing the current section: the explicit error boundary, and in autocommit
     * the commit point for the section's implicit transaction. Like {@link #queue}, this only
     * buffers; the Sync reaches the server on the next flush (a full window, {@link #flush()}, a
     * handle read, or {@link #close()}).
     */
    public void sync() {
        requireUsable();
        exchange.append(Sync.instance());
        unflushed.add(new SyncPoint(currentSection));
        currentSection++;
        forgetUnnamedStatement(); // no Parse reuse across a Sync boundary
        maybeAutoFlush();
    }

    /**
     * Writes everything queued to the server and reads every outstanding response into the queued
     * handles' buffers (rows detached and retained until their handle is read). Useful to overlap
     * server work with client-side work before the first {@code results()} call; reads and
     * {@link #close()} flush on their own, so calling this is never required for progress.
     */
    public void flush() {
        requireUsable();
        underQueryTimeout(() -> {
            flushOutbound();
            drainAll();
        });
    }

    /**
     * Drains everything outstanding through the last flushed Sync's ReadyForQuery and throws any
     * commit-time error that arrived at that Sync boundary -- a {@code DEFERRABLE INITIALLY
     * DEFERRED} constraint firing at the implicit COMMIT, or a serialization failure raised by
     * COMMIT itself. A section's statements report their {@code CommandComplete} <em>before</em> the
     * Sync commits, so their reads look successful even when the COMMIT then rolls the section back;
     * a caller that needs the commit outcome (the JDBC window-atomic statement batch) calls this
     * after reading a section's statements to make the section truly atomic. The connection stays
     * usable whether or not this throws. No-op when nothing is outstanding.
     */
    public void completeSection() {
        requireUsable();
        underQueryTimeout(() -> {
            flushOutbound();
            drainAll();
        });
        if (pendingCommitError != null) {
            PgServerMessage error = pendingCommitError;
            pendingCommitError = null;
            throw PgExceptions.fromServerMessage(error);
        }
    }

    /**
     * Discards the queued-but-unwritten tail (those handles read as never-flushed), drains every
     * outstanding response (unread results are discarded, like {@link PgResultStream#close()}),
     * restores the connection to protocol alignment with a final Sync when one is due, and
     * releases it. Idempotent.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (openStream != null) {
            openStream.close();
            openStream = null;
        }
        try {
            if (!connection.isBroken()) {
                // The unflushed tail was never sent; drop its bytes and mark its handles.
                for (Object piece : unflushed) {
                    if (piece instanceof PipelineHandle handle) {
                        handle.markAbandoned();
                    }
                }
                unflushed.clear();
                exchange.beginWindow();
                pendingNames.clear(); // their Parses were in the dropped tail; never sent, never Close
                for (PipelineHandle handle : unread) {
                    handle.discardRows = true;
                    handle.bufferedRows.clear();
                }
                underQueryTimeout(() -> {
                    drainAll();
                    if (!atSyncBoundary) {
                        // Statements ran after the last Sync: their implicit transaction is still
                        // open server-side and the next request would join this pipeline. A final
                        // Sync realigns the protocol (and commits them in autocommit, ADR-0019).
                        exchange.append(Sync.instance());
                        unflushed.add(new SyncPoint(currentSection));
                        flushOutbound();
                        drainAll();
                    }
                });
                // Hand the pipeline's named statements to the connection for lazy deallocation at its
                // next idle boundary (batched with any other pending Closes; no dedicated round trip
                // here). The next pipeline's requireIdle drains these before it reuses the names.
                connection.deallocatePipelineStatements(sentNames);
            }
        } catch (RuntimeException e) {
            connection.markBroken();
            throw e;
        } finally {
            unread.clear();
            sentNames.clear();
            statementCache.clear();
            connection.onQueryComplete(lastStatus != null ? lastStatus : connection.transactionStatus());
        }
    }

    // -- Reading (FIFO). --

    /** Resolves a bulk-bind unit's counts: the {@link PgPipelineBatch#counts()} implementation. */
    long[] countsFor(CorePipelineBatch target) {
        beginRead(target, "batch's counts were");
        if (!target.resolved()) {
            flushOutbound();
            underQueryTimeout(() -> {
                while (!target.resolved()) {
                    if (inFlight.isEmpty()) {
                        throw protocolDesync("pipeline lost track of bulk responses");
                    }
                    step(null);
                }
            });
        }
        return target.finishCounts();
    }

    /**
     * Shared read preamble for {@link #countsFor}/{@link #resultsFor}: rejects a re-read (a
     * failed/skipped handle re-throws its failure) or a closed pipeline, then auto-completes every
     * earlier unread handle -- draining and discarding its rows, the {@link PgResultStream#close()}
     * philosophy -- so the target is next in FIFO order, and marks the target consumed. {@code what}
     * names the handle's result for the one-shot error message.
     */
    private void beginRead(PipelineHandle target, String what) {
        requireNoOpenStream();
        if (target.consumed) {
            target.throwReadFailure();
            throw new PgException("this pipeline " + what + " already consumed (handles are one-shot)");
        }
        if (closed) {
            target.throwReadFailure();
            throw new PgException("pipeline is closed");
        }
        while (unread.peek() != null && unread.peek() != target) {
            PipelineHandle earlier = unread.poll();
            earlier.discardRows = true;
            earlier.bufferedRows.clear();
            earlier.consumed = true;
        }
        if (unread.peek() == target) {
            unread.poll();
        }
        target.consumed = true;
    }

    /** Serves {@code target}'s result: the {@link PgPipelineStatement#results()} implementation. */
    PgResultStream resultsFor(PipelineHandle target) {
        beginRead(target, "statement's results were");
        if (target.state == PipelineHandle.State.QUEUED) {
            // Still in the unflushed tail (QUEUED encodes exactly that): write it to the server.
            flushOutbound();
        }
        Runnable disarm = connection.armQueryTimeout();
        boolean handedToStream = false;
        try {
            // Drain earlier pieces (their rows discard via the FIFO marking above) until the
            // target is resolved (buffered/failed/skipped) or is the front of the wire.
            while (!target.resolved() && inFlight.peek() != target) {
                if (inFlight.isEmpty()) {
                    throw protocolDesync("pipeline lost track of statement responses");
                }
                step(null);
            }
            // Consume the target's acks: through RowDescription when rows follow (the stream
            // starts at the row phase), or all the way to the terminal for a command-only result
            // (NoData never sets ackConsumed), mirroring PullResultStream's priming.
            while (!target.resolved() && !target.ackConsumed) {
                step(target);
            }
            target.throwReadFailure();
            PipelineResultStream stream = new PipelineResultStream(connection, this, target, disarm);
            if (!stream.finished()) {
                openStream = stream;
                handedToStream = true; // the stream's close/terminal disarms via its hook
            }
            return stream;
        } finally {
            if (!handedToStream && disarm != null) {
                disarm.run();
            }
        }
    }

    /**
     * Serves the open stream's next live row off the wire, or {@code null} when the statement
     * completed. The returned row is the decoder's transient instance, valid until the next pull
     * (the {@link Row} lifetime contract, ADR-0005).
     */
    @Nullable
    DataRow nextLiveRow(PipelineHandle target) {
        // resultsFor() drained every earlier piece before handing out a live stream, so while the
        // target is unresolved it is the front piece and step() attributes rows to it directly.
        while (!target.resolved()) {
            BackendMessage message = step(target);
            if (message instanceof DataRow row) {
                return row;
            }
        }
        target.throwReadFailure();
        return null;
    }

    void streamClosed(PipelineResultStream stream) {
        if (openStream == stream) {
            openStream = null;
        }
    }

    // -- The reader: attributes one backend message to the front in-flight piece. --

    /**
     * Pulls one backend message and routes it to the front in-flight piece. When {@code liveFor}
     * is the front piece, its DataRows are returned to the caller (transient) instead of being
     * buffered. Returns the pulled message.
     */
    private BackendMessage step(@Nullable PipelineHandle liveFor) {
        BackendMessage message = connection.pullNonAsync();
        Object front = inFlight.peek();
        switch (message) {
            case ReadyForQuery ready -> {
                if (!(front instanceof SyncPoint)) {
                    throw protocolDesync("ReadyForQuery arrived while a statement's responses were pending");
                }
                inFlight.poll();
                lastStatus = ready.status();
                atSyncBoundary = true;
                failedSection = -1;
                failedSectionError = null;
            }
            case ErrorResponse error -> {
                PgServerMessage serverError = ServerErrors.toServerMessage(error.fields());
                if (front instanceof SyncPoint sync) {
                    // A commit-time error at the section's Sync boundary: e.g. a DEFERRABLE
                    // INITIALLY DEFERRED constraint firing at the implicit COMMIT, or a
                    // serialization failure raised by COMMIT itself. No statement piece is in
                    // flight -- the section's statements already resolved (that is why the
                    // SyncPoint is the front) -- so there is nothing to attribute the error to and
                    // desyncing here would wrongly mark the connection broken. Record it against
                    // the section (like readSection's first-error-wins capture) and leave the
                    // SyncPoint in flight; the following ReadyForQuery polls it and recovers. Also
                    // stash it as a pending commit error so a caller that needs the section's commit
                    // outcome (the JDBC window-atomic batch) can observe it via completeSection()
                    // rather than have the recovery silently swallow it.
                    if (pendingCommitError == null) {
                        pendingCommitError = serverError;
                    }
                    failSection(sync.section(), serverError);
                } else {
                    PipelineHandle handle = requireFront(front);
                    inFlight.poll();
                    atSyncBoundary = false;
                    handle.onError(serverError);
                    evictOnInvalidation(handle, serverError);
                    failSection(handle.section, serverError);
                }
            }
            case ParseComplete ignored -> requireFront(front);
            case BindComplete ignored -> requireFront(front);
            case RowDescription description -> {
                PipelineHandle handle = requireFront(front);
                handle.onMetadata(description);
                handle.ackConsumed = true;
                cachePreparedShape(handle, true);
            }
            case NoData ignored -> cachePreparedShape(requireFront(front), false); // command-only
            case DataRow row -> {
                PipelineHandle handle = requireFront(front);
                if (handle != liveFor) {
                    handle.onBufferedRow(row);
                }
            }
            case CommandComplete complete -> {
                PipelineHandle handle = requireFront(front);
                if (handle.onCommandComplete(complete)) {
                    inFlight.poll();
                    atSyncBoundary = false;
                }
            }
            case EmptyQueryResponse ignored -> {
                PipelineHandle handle = requireFront(front);
                if (handle.onEmptyQuery()) {
                    inFlight.poll();
                    atSyncBoundary = false;
                }
            }
            default ->
                throw protocolDesync("unexpected message in pipeline response: "
                        + message.getClass().getSimpleName());
        }
        return message;
    }

    /** Reads until every flushed piece's responses are consumed (read-ahead buffering mode). */
    private void drainAll() {
        while (!inFlight.isEmpty()) {
            step(null);
        }
    }

    /**
     * Records a section failure: the server discards this section's remaining messages until its
     * Sync, so every later in-flight piece of the section resolves as skipped without any wire
     * traffic. If the section's Sync is still client-side, the section's queued statements are
     * skipped before they are sent and a Sync is put on the wire -- injected if the caller never
     * queued one (the deferred-Sync precedent) -- so a ReadyForQuery arrives to recover on.
     */
    private void failSection(int section, PgServerMessage cause) {
        failedSection = section;
        failedSectionError = cause;
        // A statement in this section may have failed at Parse, so the unnamed statement's parsed
        // state is now unknown; drop the reuse marker so the recovered next section re-parses.
        forgetUnnamedStatement();
        while (inFlight.peek() instanceof PipelineHandle handle && handle.section == section) {
            inFlight.poll();
            handle.markSkipped(cause);
        }
        if (inFlight.peek() instanceof SyncPoint) {
            return; // the section's Sync is already on the wire; its ReadyForQuery recovers
        }
        while (unflushed.peek() instanceof PipelineHandle handle && handle.section == section) {
            unflushed.poll();
            handle.markSkipped(cause);
        }
        if (!(unflushed.peek() instanceof SyncPoint)) {
            exchange.append(Sync.instance());
            unflushed.addFirst(new SyncPoint(section));
            if (section == currentSection) {
                currentSection++; // the injected Sync closed the caller's current section
            }
        }
        flushOutbound();
    }

    // -- Writing. --

    /** Flushes the window once the byte budget fills, buffering every outstanding response. */
    private void maybeAutoFlush() {
        if (exchange.windowFull()) {
            underQueryTimeout(() -> {
                flushOutbound();
                drainAll();
            });
        }
    }

    /** Runs {@code body} with the query timeout armed, disarming it afterward (may be a no-op). */
    private void underQueryTimeout(Runnable body) {
        Runnable disarm = connection.armQueryTimeout();
        try {
            body.run();
        } finally {
            if (disarm != null) {
                disarm.run();
            }
        }
    }

    /**
     * Writes the buffered window to the socket, moving its pieces in flight. A window whose last
     * piece is not a Sync gets a protocol Flush appended so the server emits the responses now
     * instead of buffering them. Statements queued for an already-failed section resolve as
     * skipped instead of expecting responses (the server discards them).
     */
    private void flushOutbound() {
        if (unflushed.isEmpty()) {
            return;
        }
        if (!(unflushed.peekLast() instanceof SyncPoint)) {
            exchange.append(Flush.instance());
        }
        channel.flush();
        // The buffered first-sight Parses are now on the wire, so their statements exist server-side
        // and must be Closed at the end (a still-buffered name would be dropped, not Closed).
        if (!pendingNames.isEmpty()) {
            sentNames.addAll(pendingNames);
            pendingNames.clear();
        }
        exchange.beginWindow();
        for (Object piece : unflushed) {
            if (piece instanceof PipelineHandle handle) {
                if (failedSection >= 0 && handle.section == failedSection) {
                    handle.markSkipped(failedSectionError);
                    continue;
                }
                handle.state = PipelineHandle.State.IN_FLIGHT;
                inFlight.add(handle);
            } else {
                inFlight.add(piece);
            }
        }
        unflushed.clear();
    }

    // -- Guards and helpers. --

    /** Drops the unnamed-statement Parse-reuse marker so the next {@link #queue} re-parses. */
    private void forgetUnnamedStatement() {
        unnamedSql = null;
        unnamedOids = null;
    }

    /**
     * Records a named statement's row shape the first time its Describe response is seen, so later
     * sights of the same statement can skip the Describe and read against this cached metadata
     * (the Describe-once path). No-op for unnamed statements or once the shape is known.
     */
    private void cachePreparedShape(PipelineHandle handle, boolean returnsRows) {
        Prepared prepared = handle.prepared;
        if (prepared != null && !prepared.shapeKnown) {
            prepared.metadata = handle.metadata; // EMPTY for a command (NoData never set it)
            prepared.returnsRows = returnsRows;
            prepared.shapeKnown = true;
        }
    }

    /**
     * Stops reusing a named statement whose entry is no longer trustworthy: a Parse that never
     * confirmed a shape (it may have failed, so the statement does not exist), or a runtime
     * {@code 0A000}/{@code 26000} that invalidated the cached statement or plan. A later queue of the
     * same SQL then re-parses under a fresh name; the evicted name still gets a (harmless, idempotent)
     * Close at {@link #close()}.
     */
    private void evictOnInvalidation(PipelineHandle handle, PgServerMessage error) {
        Prepared prepared = handle.prepared;
        if (prepared == null) {
            return;
        }
        if (!prepared.shapeKnown || SqlStates.invalidatedPreparedStatement(error.sqlState())) {
            statementCache.values().remove(prepared);
        }
    }

    private void requireUsable() {
        if (closed) {
            throw new PgException("pipeline is closed");
        }
        requireNoOpenStream();
        if (connection.isBroken()) {
            throw new PgConnectionException("connection is broken");
        }
    }

    private void requireNoOpenStream() {
        if (openStream != null) {
            throw new PgException("a pipeline result stream is open: drain or close it first");
        }
    }

    private PipelineHandle requireFront(Object front) {
        if (front instanceof PipelineHandle handle) {
            return handle;
        }
        throw protocolDesync("statement response arrived with no statement in flight");
    }

    private PgException protocolDesync(String message) {
        connection.markBroken();
        return new PgConnectionException(message);
    }
}
