package org.postgresql.client.core;

import java.util.ArrayDeque;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.RowDescription;

/**
 * Internal state shared by the pipeline's queued-unit handles (ADR-0019): the Sync section the
 * unit belongs to, its response lifecycle, and the read-ahead buffer the pipeline's reader fills
 * when it drains flushed responses before the caller asks for them. The published handle types
 * ({@link PgPipelineStatement}, {@link PgPipelineBatch}) expose only their read method; everything here is driven by
 * {@link PgPipeline}'s reader on the connection's single thread (ADR-0005).
 */
abstract sealed class PipelineHandle permits CorePipelineStatement, CorePipelineBatch, BulkPipelineChunk {

    enum State {
        /** Appended to the outbound buffer; not yet written to the socket. */
        QUEUED,
        /** On the wire; its responses have not been fully consumed yet. */
        IN_FLIGHT,
        /** All responses consumed into the handle (rows buffered, summary set). */
        COMPLETE,
        /** The server reported an error for this unit; {@link #error} holds it. */
        FAILED,
        /** An earlier unit in the same section failed, so the server discarded this one. */
        SKIPPED,
        /** The pipeline was closed before this unit was ever flushed. */
        ABANDONED
    }

    final int section;
    State state = State.QUEUED;

    @Nullable
    PgServerMessage error;

    @Nullable
    PgServerMessage skipCause;

    boolean consumed;
    /** True once the pre-row acknowledgements (through RowDescription/NoData) were consumed. */
    boolean ackConsumed;
    /** When set, buffered rows are dropped instead of retained (a FIFO auto-completed handle). */
    boolean discardRows;

    RowMetadata metadata = SimpleRowMetadata.EMPTY;

    @Nullable
    ResultSummary summary;

    final ArrayDeque<DataRow> bufferedRows = new ArrayDeque<>();

    /**
     * The named-statement cache entry this unit was bound against, or null when the pipeline uses the
     * unnamed statement (statements only). The reader caches the statement's row shape into it, and
     * invalidation (0A000/26000, or a Parse that never confirmed) evicts it (ADR-0019 statement
     * cache).
     */
    PgPipeline.@Nullable Prepared prepared;

    PipelineHandle(int section) {
        this.section = section;
    }

    /** Whether the reader is done with this unit (nothing more arrives for it on the wire). */
    boolean resolved() {
        return state == State.COMPLETE || state == State.FAILED || state == State.SKIPPED || state == State.ABANDONED;
    }

    void onMetadata(RowDescription description) {
        metadata = SimpleRowMetadata.of(description);
    }

    /**
     * Buffers one read-ahead row. The decoder reuses its {@link DataRow} instance, so the row is
     * {@link DataRow#detach() detached} (three allocations, ADR-0005's sanctioned copy) unless this
     * handle's rows are being discarded.
     */
    void onBufferedRow(DataRow row) {
        if (!discardRows) {
            bufferedRows.add(row.detach());
        }
    }

    /** Handles this unit's CommandComplete; returns true when the unit's responses are complete. */
    boolean onCommandComplete(CommandComplete complete) {
        summary = SimpleResultSummary.of(complete);
        state = State.COMPLETE;
        return true;
    }

    /** Handles an EmptyQueryResponse; returns true when the unit's responses are complete. */
    boolean onEmptyQuery() {
        summary = SimpleResultSummary.emptyQuery();
        state = State.COMPLETE;
        return true;
    }

    void onError(PgServerMessage serverError) {
        error = serverError;
        state = State.FAILED;
        bufferedRows.clear();
    }

    void markSkipped(@Nullable PgServerMessage cause) {
        skipCause = cause;
        state = State.SKIPPED;
        bufferedRows.clear();
    }

    void markAbandoned() {
        state = State.ABANDONED;
        bufferedRows.clear();
    }

    /** Throws the unit's failure for a read: its own server error, or the section's skip cause. */
    void throwReadFailure() {
        if (state == State.FAILED) {
            throw PgExceptions.fromServerMessage(
                    Objects.requireNonNull(error, "a FAILED piece carries the error that failed it"));
        }
        if (state == State.SKIPPED) {
            throw new PgException(
                    "statement skipped: an earlier statement in the same pipeline section failed",
                    skipCause == null ? null : PgExceptions.fromServerMessage(skipCause));
        }
        if (state == State.ABANDONED) {
            throw new PgException("statement was never flushed: the pipeline was closed before it was sent");
        }
    }
}
