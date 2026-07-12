package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.DataRow;

/**
 * The pull cursor over one pipelined statement's result (ADR-0019). Rows the pipeline read ahead
 * (already detached into the handle's buffer) are served first, then the remainder streams live
 * off the wire. Unlike {@link PullResultStream}, the end of this statement is its CommandComplete
 * -- not ReadyForQuery -- and closing it must not release the connection: both belong to the
 * owning {@link PgPipeline}, which stays busy until its own close. That different lifecycle is why
 * this is a separate implementation rather than a {@link PullResultStream} subclass.
 *
 * <p>The per-value size cap (ADR-0008) is enforced here, at expose time, exactly as the
 * shared cursor does: a violating row ends the result (remaining rows are discarded) and throws,
 * with the pipeline left usable.
 */
final class PipelineResultStream implements PgResultStream {

    private final PgPipeline pipeline;
    private final PipelineHandle handle;
    private final SizeLimits sizeLimits;
    private SimpleRow row;
    private boolean rowAvailable;
    private boolean finished;
    private boolean closed;
    private Runnable onCloseHook;

    PipelineResultStream(CoreConnection connection, PgPipeline pipeline, PipelineHandle handle, Runnable onCloseHook) {
        this.pipeline = pipeline;
        this.handle = handle;
        this.sizeLimits = connection.config().sizeLimits();
        this.onCloseHook = onCloseHook;
        // Allocate the transient row whenever a row phase exists -- signalled by a RowDescription
        // having been consumed (ackConsumed), not by a positive column count. A zero-column result
        // is legal PostgreSQL (e.g. SELECT FROM generate_series(1,3)): its RowDescription declares
        // no columns yet real DataRows follow, so gating on columnCount() > 0 left row null and
        // next() NPEd on row.update(). A command-only result (NoData, never ackConsumed) yields no
        // DataRow, so it still skips the allocation (task 13a).
        if (handle.ackConsumed) {
            this.row = new SimpleRow(handle.metadata, connection);
        }
        // A command-only or already-buffered-empty result has nothing to read; finish immediately
        // so the pipeline is not blocked on an open stream (the ADR-0005 auto-release analogue).
        if (handle.bufferedRows.isEmpty() && handle.resolved()) {
            finish();
        }
    }

    /** Whether the stream completed at construction (nothing left to read or block on). */
    boolean finished() {
        return finished;
    }

    @Override
    public boolean next() {
        if (closed || finished) {
            rowAvailable = false;
            return false;
        }
        DataRow next = handle.bufferedRows.poll();
        if (next == null && !handle.resolved()) {
            next = pullLive();
        }
        if (next == null) {
            rowAvailable = false;
            finish();
            return false;
        }
        checkValueLengths(next);
        row.update(next);
        rowAvailable = true;
        return true;
    }

    private DataRow pullLive() {
        try {
            return pipeline.nextLiveRow(handle);
        } catch (RuntimeException e) {
            // The statement failed mid-rows (or the connection broke): the pipeline already
            // recovered its section state; this stream is over.
            finish();
            throw e;
        }
    }

    @Override
    public Row currentRow() {
        if (!rowAvailable) {
            throw new IllegalStateException(
                    "no current row: call next() and check it returned true before currentRow()");
        }
        return row;
    }

    @Override
    public RowMetadata metadata() {
        return handle.metadata;
    }

    @Override
    public ResultSummary summary() {
        return handle.summary;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        rowAvailable = false;
        handle.bufferedRows.clear();
        try {
            // Early termination: discard this statement's remaining live rows so the wire is
            // positioned at the next piece; the pipeline itself stays open.
            while (!handle.resolved() && !finished) {
                try {
                    if (pipeline.nextLiveRow(handle) == null) {
                        break;
                    }
                } catch (RuntimeException ignored) {
                    break; // the failure already resolved the handle; nothing more arrives
                }
            }
        } finally {
            finish();
        }
    }

    /** Ends the stream exactly once: releases the pipeline's open-stream slot and the timer. */
    private void finish() {
        if (finished) {
            return;
        }
        finished = true;
        rowAvailable = false;
        pipeline.streamClosed(this);
        if (onCloseHook != null) {
            onCloseHook.run();
            onCloseHook = null;
        }
    }

    /** The opt-in per-value cap (ADR-0008), applied at expose time like the shared cursor. */
    private void checkValueLengths(DataRow dataRow) {
        if (!sizeLimits.limitsValues()) {
            return;
        }
        for (int i = 0; i < dataRow.columnCount(); i++) {
            int length = dataRow.columnLength(i);
            if (length < 0) {
                continue; // SQL NULL
            }
            try {
                sizeLimits.checkValueLength(length);
            } catch (PgException tooLarge) {
                close();
                throw tooLarge;
            }
        }
    }
}
