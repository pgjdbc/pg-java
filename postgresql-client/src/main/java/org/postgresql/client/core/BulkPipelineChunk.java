package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.RowDescription;

/**
 * One window-sized slice of a bulk-bind unit ({@link PgPipelineBatch}, ADR-0019): a run of
 * Bind/Execute pairs small enough to flush under the pipeline's byte budget. Chunks are the
 * pieces the pipeline's reader tracks -- each expects one CommandComplete per set and reports
 * straight into the parent handle's counts array, so a bulk of any size flushes window-by-window
 * with zero per-set allocation (the batch facade's discipline, N5.7). Row-returning sets are
 * rejected exactly as {@link CoreConnection#executeBatch} rejects them (A9-F1): the first
 * RowDescription/DataRow records a client error on the parent and counting stops, while the chunk
 * still drains to its end.
 */
final class BulkPipelineChunk extends PipelineHandle {

    private final CorePipelineBatch parent;
    private int expectedSets;
    private int seen;
    private boolean notified;

    BulkPipelineChunk(CorePipelineBatch parent, int section) {
        super(section);
        this.parent = parent;
    }

    /** Called per appended set while the chunk is being queued. */
    void addSet() {
        expectedSets++;
    }

    CorePipelineBatch parent() {
        return parent;
    }

    @Override
    void onMetadata(RowDescription description) {
        parent.recordRowError();
    }

    @Override
    void onBufferedRow(DataRow row) {
        parent.recordRowError();
    }

    @Override
    boolean onCommandComplete(CommandComplete complete) {
        return completeSet(complete.hasAffectedRows() ? complete.affectedRows() : 0L);
    }

    @Override
    boolean onEmptyQuery() {
        // An empty-SQL set completes with no update count; count it as zero.
        return completeSet(0L);
    }

    /** Records one set's completion; returns true (and resolves the chunk) once every set is seen. */
    private boolean completeSet(long affectedRows) {
        parent.recordSetComplete(affectedRows);
        seen++;
        if (seen >= expectedSets) {
            state = State.COMPLETE;
            notifyResolved();
            return true;
        }
        return false;
    }

    @Override
    void onError(PgServerMessage serverError) {
        super.onError(serverError);
        parent.recordChunkFailure(serverError);
        notifyResolved();
    }

    @Override
    void markSkipped(@Nullable PgServerMessage cause) {
        super.markSkipped(cause);
        parent.recordChunkSkipped(cause);
        notifyResolved();
    }

    @Override
    void markAbandoned() {
        super.markAbandoned();
        notifyResolved(); // keep the parent's unresolved-chunk count consistent on pipeline close
    }

    /** Signals the parent that this chunk reached a terminal state, at most once. */
    private void notifyResolved() {
        if (!notified) {
            notified = true;
            parent.chunkResolved();
        }
    }
}
