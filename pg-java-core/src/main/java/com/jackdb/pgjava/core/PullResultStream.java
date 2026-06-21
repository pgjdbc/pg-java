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

    protected SimpleRow row;
    protected RowMetadata metadata = SimpleRowMetadata.EMPTY;
    protected ResultSummary summary;
    protected boolean rowAvailable;
    protected boolean resultEnded;
    private boolean readyForQuerySeen;
    private TransactionStatus finalStatus;
    private boolean closed;
    private Runnable onCloseHook;

    protected PullResultStream(CoreConnection connection) {
        this.connection = connection;
        this.channel = connection.channelForExecutor();
    }

    /** Subclasses call this once, after the request has been sent, to read up to the first row. */
    protected final void start() {
        prime();
        this.row = new SimpleRow(metadata, connection);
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
                    row.update(dataRow);
                    rowAvailable = true;
                    return true;
                }
                case CommandComplete complete -> {
                    summary = SimpleResultSummary.of(complete);
                    resultEnded = true;
                    rowAvailable = false;
                    return false;
                }
                case PortalSuspended ignored -> {
                    if (onPortalSuspended()) {
                        continue; // a fresh Execute was issued; keep reading rows
                    }
                    resultEnded = true;
                    rowAvailable = false;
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

    /** Registers an action to run when the stream is closed (used to cancel a query-timeout timer). */
    final void onClose(Runnable action) {
        this.onCloseHook = action;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        rowAvailable = false;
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
            }
        }
    }

    /** Drains to ReadyForQuery and throws the server error (the connection stays reusable). */
    protected final void failAndDrain(ErrorResponse error) {
        drainToReadyForQuery();
        connection.onQueryComplete(finalStatus != null ? finalStatus : connection.transactionStatus());
        throw PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
    }

    /**
     * Hook to finish the protocol cycle before draining. The extended executor in fetch-size mode
     * defers its {@code Sync} (it uses {@code Flush} between batches); it sends the deferred
     * {@code Sync} here so a {@code ReadyForQuery} arrives to drain to. Default: nothing.
     */
    protected void ensureSyncSent() {}

    /** Reads (and discards) any remaining messages through ReadyForQuery. */
    protected final void drainToReadyForQuery() {
        ensureSyncSent();
        while (!readyForQuerySeen) {
            BackendMessage message = pull();
            if (message instanceof ReadyForQuery ready) {
                readyForQuerySeen = true;
                finalStatus = ready.status();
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
