package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.ServerErrors;

/**
 * The handle for a bulk-bind unit queued on a {@link PgPipeline} (ADR-0019): one statement bound
 * over N parameter sets, resolving to one update count per set -- the batch shape, expressible on
 * the pipeline without a handle per row. Internally the sets stream as window-sized
 * {@link BulkPipelineChunk chunks} with zero per-set allocation.
 *
 * <p>Unlike {@link CoreConnection#executeBatch}, whose windows each commit as their own implicit
 * transaction, a bulk unit's commit boundaries are wherever the caller placed
 * {@link PgPipeline#sync()}: the prefix counts carried by a failure are <em>completed</em> sets,
 * and whether they are committed depends on that Sync placement.
 */
public final class PgPipelineBatch extends PipelineHandle {

    private final PgPipeline pipeline;
    private final long[] counts;
    private final List<BulkPipelineChunk> chunks = new ArrayList<>();
    /** Chunks queued but not yet resolved; the read loop polls {@link #resolved()} per message. */
    private int unresolvedChunks;

    private int counted;
    private @Nullable PgServerMessage failure;
    private @Nullable PgServerMessage chunkSkipCause;
    private boolean rowErrorRecorded;

    PgPipelineBatch(PgPipeline pipeline, int section, int totalSets) {
        super(section);
        this.pipeline = pipeline;
        this.counts = new long[totalSets];
    }

    /**
     * One update count per parameter set, blocking until every set resolves; one-shot. On a
     * failure -- the server erroring a set, an earlier statement failing the section, or a
     * row-returning set (bulk entries must be row-count statements, mirroring
     * {@code executeBatch}) -- throws a {@link PgBatchException} carrying the counts of the sets
     * that completed before it.
     */
    public long[] counts() {
        return pipeline.countsFor(this);
    }

    // -- Aggregation from the chunks (driven by the pipeline's reader). --

    void recordSetComplete(long affectedRows) {
        if (failure == null && !rowErrorRecorded && counted < counts.length) {
            counts[counted++] = affectedRows;
        }
    }

    void recordRowError() {
        if (!rowErrorRecorded && failure == null) {
            rowErrorRecorded = true;
            failure = ServerErrors.client("0100E", "A result was returned when none was expected.");
        }
    }

    void recordChunkFailure(PgServerMessage serverError) {
        if (failure == null) {
            failure = serverError;
        }
    }

    void recordChunkSkipped(@Nullable PgServerMessage cause) {
        if (chunkSkipCause == null) {
            chunkSkipCause = cause;
        }
    }

    BulkPipelineChunk newChunk() {
        BulkPipelineChunk chunk = new BulkPipelineChunk(this, section);
        chunks.add(chunk);
        unresolvedChunks++;
        return chunk;
    }

    /** A chunk reached a terminal state (complete/failed/skipped); called exactly once per chunk. */
    void chunkResolved() {
        unresolvedChunks--;
    }

    /** The counts recorded so far (for a queue-time failure after flushed chunks already ran). */
    long[] countedPrefix() {
        return Arrays.copyOf(counts, counted);
    }

    /**
     * Whether a flushed chunk has already failed -- a server error or a row-returning set on this
     * unit, or an earlier statement failing the section (chunk skip). The queueing loop checks this
     * after every mid-bulk drain: once it is true the server has discarded the rest of the section
     * and a recovery Sync has opened a fresh implicit transaction, so any set still to be encoded
     * must not be sent (it would apply silently and uncounted).
     */
    boolean hasFailed() {
        return failure != null || chunkSkipCause != null;
    }

    @Override
    boolean resolved() {
        if (state == State.SKIPPED || state == State.ABANDONED) {
            return true; // resolved before any chunk was queued (failed section / closed pipeline)
        }
        // Chunks resolve FIFO and each decrements the counter once, so this is O(1) per poll rather
        // than an O(chunks) scan on every pulled message (an O(sets x chunks) bulk read otherwise).
        return unresolvedChunks == 0;
    }

    /** The read outcome once every chunk resolved: the counts, or the aggregated failure. */
    long[] finishCounts() {
        throwReadFailure(); // skipped-before-queueing or abandoned
        if (failure != null) {
            throw new PgBatchException(failure, Arrays.copyOf(counts, counted));
        }
        if (chunkSkipCause != null) {
            // An earlier statement failed the section before (or while) the sets ran: the
            // completed prefix is reported the same way a mid-bulk server failure is.
            throw new PgBatchException(chunkSkipCause, Arrays.copyOf(counts, counted));
        }
        return counts.clone();
    }
}
