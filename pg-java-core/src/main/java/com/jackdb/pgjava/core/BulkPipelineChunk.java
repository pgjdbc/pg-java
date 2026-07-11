package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.DataRow;
import com.jackdb.pgjava.protocol.message.RowDescription;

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

    private final PgPipelineBatch parent;
    private int expectedSets;
    private int seen;

    BulkPipelineChunk(PgPipelineBatch parent, int section) {
        super(section);
        this.parent = parent;
    }

    /** Called per appended set while the chunk is being queued. */
    void addSet() {
        expectedSets++;
    }

    PgPipelineBatch parent() {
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
        parent.recordSetComplete(complete.hasAffectedRows() ? complete.affectedRows() : 0L);
        seen++;
        if (seen >= expectedSets) {
            state = State.COMPLETE;
            return true;
        }
        return false;
    }

    @Override
    boolean onEmptyQuery() {
        // An empty-SQL set completes with no update count; count it as zero like the terminal
        // handling above so the chunk's accounting stays aligned.
        parent.recordSetComplete(0L);
        seen++;
        if (seen >= expectedSets) {
            state = State.COMPLETE;
            return true;
        }
        return false;
    }

    @Override
    void onError(PgServerMessage serverError) {
        super.onError(serverError);
        parent.recordChunkFailure(serverError);
    }

    @Override
    void markSkipped(PgServerMessage cause) {
        super.markSkipped(cause);
        parent.recordChunkSkipped(cause);
    }
}
