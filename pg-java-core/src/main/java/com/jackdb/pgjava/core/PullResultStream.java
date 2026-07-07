package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.DataRow;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.NoticeResponse;
import com.jackdb.pgjava.protocol.message.NotificationResponse;
import com.jackdb.pgjava.protocol.message.ParameterStatus;
import com.jackdb.pgjava.protocol.message.PortalSuspended;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import com.jackdb.pgjava.protocol.message.TransactionStatus;

/**
 * Shared pull-cursor mechanics for the simple and extended query executors (ADR-0005): the
 * transient {@link Row}, the row-lifetime and connection-busy enforcement, async-message
 * routing, error/broken handling, and draining to {@code ReadyForQuery}. Subclasses provide
 * {@link #prime()} (reading up to the first row or the result end) and may override
 * {@link #onPortalSuspended()} to resume a bounded portal.
 */
abstract class PullResultStream implements PgResultStream {

    protected final CoreConnection connection;
    protected final WireChannel channel;
    // The value-size limits are fixed for the connection, so resolve them once instead of per row.
    private final SizeLimits sizeLimits;

    protected SimpleRow row;
    protected RowMetadata metadata = SimpleRowMetadata.EMPTY;
    protected ResultSummary summary;
    protected boolean rowAvailable;
    protected boolean resultEnded;
    private boolean readyForQuerySeen;
    private TransactionStatus finalStatus;
    private PgException drainError;
    private boolean closed;
    private boolean released;
    private Runnable onCloseHook;

    /**
     * The close hook (e.g. the query-timeout disarm action) is a constructor argument so it is
     * registered before {@code start()}/{@code prime()} runs: a result that completes -- or fails
     * -- during priming still disarms the timer (analysis-004 F8). May be {@code null}.
     */
    protected PullResultStream(CoreConnection connection, Runnable onCloseHook) {
        this.connection = connection;
        this.channel = connection.channelForExecutor();
        this.sizeLimits = connection.config().sizeLimits();
        this.onCloseHook = onCloseHook;
    }

    /** Subclasses call this once, after the request has been sent, to read up to the first row. */
    protected final void start() {
        prime();
        // A command-only result (no columns) or one that already ended during priming (a zero-row or
        // empty query) never yields a DataRow, so it never needs the transient row: only allocate it
        // when the result has columns and is still open (task 13a). next() dereferences row solely
        // after a DataRow, which cannot arrive in either skipped case, so leaving it null is safe.
        if (metadata.columnCount() > 0 && !resultEnded) {
            this.row = new SimpleRow(metadata, connection);
        }
        if (resultEnded) {
            // A zero-row, command, or empty-query result completes during priming; release the
            // connection now so the caller need not close() a stream that yielded no rows (ADR-0005).
            completeAndRelease();
        }
    }

    /** Reads up to the first row, the result tag, or an error; sets {@link #metadata}/{@link #summary}. */
    protected abstract void prime();

    @Override
    public boolean next() {
        if (closed || resultEnded) {
            rowAvailable = false;
            return false;
        }
        while (true) {
            BackendMessage message = pull();
            switch (message) {
                case DataRow dataRow -> {
                    checkValueLengths(dataRow);
                    row.update(dataRow);
                    rowAvailable = true;
                    return true;
                }
                case CommandComplete complete -> {
                    summary = SimpleResultSummary.of(complete);
                    resultEnded = true;
                    rowAvailable = false;
                    completeAndRelease();
                    return false;
                }
                case PortalSuspended ignored -> {
                    if (onPortalSuspended()) {
                        continue; // a fresh Execute was issued; keep reading rows
                    }
                    resultEnded = true;
                    rowAvailable = false;
                    completeAndRelease();
                    return false;
                }
                case ErrorResponse error -> {
                    resultEnded = true;
                    rowAvailable = false;
                    failAndDrain(error);
                }
                default -> throw unexpected(message);
            }
        }
    }

    /**
     * Called when a bounded {@code Execute} batch is exhausted ({@code PortalSuspended}). The base
     * cursor has no portal to resume and treats it as the end of the result; the extended executor
     * overrides this to issue the next {@code Execute} (C11.2).
     */
    protected boolean onPortalSuspended() {
        return false;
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
        return metadata;
    }

    @Override
    public ResultSummary summary() {
        return summary;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        rowAvailable = false;
        // If the result was fully consumed it already released the connection (completeAndRelease is
        // idempotent); otherwise this drains the remaining rows and releases here (early termination).
        completeAndRelease();
    }

    /**
     * Finishes the protocol cycle and releases the connection exactly once: drains to
     * {@code ReadyForQuery}, hands the final transaction status back to the connection, and runs the
     * close hook (e.g. cancelling a query-timeout timer). Idempotent: called when the result is
     * fully drained (auto-close, ADR-0005), on early {@link #close()}, and from {@link #failAndDrain}.
     */
    private void completeAndRelease() {
        if (released) {
            return;
        }
        released = true;
        try {
            if (!connection.isBroken()) {
                try {
                    drainToReadyForQuery();
                    connection.onQueryComplete(finalStatus != null ? finalStatus : connection.transactionStatus());
                } catch (RuntimeException e) {
                    connection.markBroken();
                }
            }
        } finally {
            if (onCloseHook != null) {
                onCloseHook.run();
                onCloseHook = null;
            }
        }
        // Thrown only after the cycle finished and the connection was released: a server error seen
        // while draining (trailing statement of a multi-statement query) must surface to the caller
        // instead of being silently discarded (analysis-004 F1).
        if (drainError != null) {
            PgException error = drainError;
            drainError = null;
            throw error;
        }
    }

    /**
     * Enforces the opt-in per-value cap (ADR-0008) before a row is exposed. Values are zero-copy
     * slices of an already-buffered frame (allocation is bounded by maxMessageLength), so this is
     * a fail-fast policy check rather than an allocation guard: on violation the result is drained
     * to ReadyForQuery first, so the connection is released clean and stays usable.
     */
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
                resultEnded = true;
                rowAvailable = false;
                completeAndRelease();
                throw tooLarge;
            }
        }
    }

    /** Drains to ReadyForQuery, releases the connection, and throws the server error (stays reusable). */
    protected final void failAndDrain(ErrorResponse error) {
        PgException exception = PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
        if (drainError == null) {
            drainError = exception; // first error wins; completeAndRelease throws it
        }
        completeAndRelease();
        throw exception; // safeguard: completeAndRelease already threw in the normal path
    }

    /**
     * Hook to finish the protocol cycle before draining. The extended executor in fetch-size mode
     * defers its {@code Sync} (it uses {@code Flush} between batches); it sends the deferred
     * {@code Sync} here so a {@code ReadyForQuery} arrives to drain to. Default: nothing.
     */
    protected void ensureSyncSent() {}

    /**
     * Reads (and discards) any remaining messages through ReadyForQuery. A trailing
     * {@code ErrorResponse} -- a later statement of a multi-statement simple query failing after an
     * earlier {@code CommandComplete} -- is captured (first error wins) rather than thrown here, so
     * the connection is not falsely marked broken; {@link #completeAndRelease()} throws it once the
     * cycle has finished cleanly.
     */
    protected final void drainToReadyForQuery() {
        ensureSyncSent();
        while (!readyForQuerySeen) {
            BackendMessage message = pull();
            if (message instanceof ReadyForQuery ready) {
                readyForQuerySeen = true;
                finalStatus = ready.status();
            } else if (message instanceof ErrorResponse error && drainError == null) {
                drainError = PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
            }
        }
    }

    /**
     * Returns the next non-async message, routing notices, notifications, and parameter-status
     * reports through the connection so runtime GUC changes apply to live session state (ADR-0011).
     */
    protected final BackendMessage pull() {
        while (true) {
            BackendMessage message = readRaw();
            switch (message) {
                case NoticeResponse notice -> connection.onNotice(ServerErrors.toNotice(notice.fields()));
                case ParameterStatus status -> connection.applyParameterStatus(status.name(), status.value());
                case NotificationResponse notification ->
                    connection.onNotification(new PgNotification(
                            notification.processId(), notification.channel(), notification.payload()));
                default -> {
                    return message;
                }
            }
        }
    }

    /** Reads the next raw backend message, marking the connection broken on a socket failure. */
    private BackendMessage readRaw() {
        try {
            return channel.next();
        } catch (PgException e) {
            connection.markBroken();
            throw e;
        }
    }

    /** A protocol violation: the message stream is out of sync, so the connection is broken. */
    protected final PgException unexpected(BackendMessage message) {
        connection.markBroken();
        return new PgConnectionException(
                "unexpected message in query response: " + message.getClass().getSimpleName());
    }
}
