package org.postgresql.client.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.ServerErrors;

/**
 * The driver's {@link PgPipelineBatch}: a {@link PipelineHandle} that aggregates one update count
 * per parameter set as its {@link BulkPipelineChunk chunks} resolve, and turns the first failure it
 * sees into the {@link PgBatchException} the read reports.
 */
final class CorePipelineBatch extends PipelineHandle implements PgPipelineBatch {

    private final CorePipeline pipeline;
    private final long[] counts;
    private final List<BulkPipelineChunk> chunks = new ArrayList<>();
    /** Chunks queued but not yet resolved; the read loop polls {@link #resolved()} per message. */
    private int unresolvedChunks;

    private int counted;
    private @Nullable PgServerMessage failure;
    private @Nullable PgServerMessage chunkSkipCause;
    private boolean rowErrorRecorded;

    CorePipelineBatch(CorePipeline pipeline, int section, int totalSets) {
        super(section);
        this.pipeline = pipeline;
        this.counts = new long[totalSets];
    }

    @Override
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
