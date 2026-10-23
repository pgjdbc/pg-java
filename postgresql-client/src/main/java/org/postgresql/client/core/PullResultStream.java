package org.postgresql.client.core;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.CopyFail;
import org.postgresql.client.protocol.message.CopyInResponse;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.EmptyQueryResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.NoticeResponse;
import org.postgresql.client.protocol.message.NotificationResponse;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.postgresql.client.protocol.message.PortalSuspended;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.RowDescription;
import org.postgresql.client.protocol.message.TransactionStatus;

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

    protected @Nullable SimpleRow row;
    protected RowMetadata metadata = SimpleRowMetadata.EMPTY;
    protected @Nullable ResultSummary summary;
    protected boolean rowAvailable;
    protected boolean resultEnded;
    private boolean readyForQuerySeen;
    private @Nullable TransactionStatus finalStatus;
    private @Nullable PgException drainError;
    /** The head of the next result, read when the current one ended; null when none is waiting. */
    private @Nullable Pending pending;

    private boolean closed;
    private boolean released;
    private final OneShot onCloseHook;

    /**
     * The close hook (e.g. the query-timeout disarm action) is a constructor argument so it is
     * registered before {@code start()}/{@code prime()} runs: a result that completes -- or fails
     * -- during priming still disarms the timer (analysis-004 F8). May be {@code null}.
     */
    protected PullResultStream(CoreConnection connection, @Nullable Runnable onCloseHook) {
        this.connection = connection;
        this.channel = connection.channelForExecutor();
        this.sizeLimits = connection.config().sizeLimits();
        this.onCloseHook = OneShot.of(onCloseHook);
    }

    /** Subclasses call this once, after the request has been sent, to read up to the first row. */
    protected final void start() {
        prime();
        // A result that already ended during priming (a command, a zero-row result or an empty
        // query) never yields a DataRow, so it never needs the transient row (task 13a). One that is
        // still open does, whatever its column count: SELECT FROM t declares no columns and still
        // sends a DataRow per row.
        if (!resultEnded) {
            this.row = new SimpleRow(metadata, connection);
        }
        if (resultEnded) {
            // A zero-row, command, or empty-query result completes during priming; release the
            // connection now so the caller need not close() a stream that yielded no rows (ADR-0005).
            finishResult();
        }
    }

    /** Reads up to the first row, the result tag, or an error; sets {@link #metadata}/{@link #summary}. */
    protected abstract void prime();

    /**
     * The transient row, which the constructor allocates for exactly the results that can yield a
     * DataRow. A DataRow arriving without one would mean the server sent rows for a result whose
     * RowDescription declared no columns, or after the result had already ended.
     */
    private SimpleRow requireRow() {
        return Objects.requireNonNull(row, "a result that yields rows has a transient row");
    }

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
                    requireRow().update(dataRow);
                    rowAvailable = true;
                    return true;
                }
                case CommandComplete complete -> {
                    summary = SimpleResultSummary.of(complete);
                    resultEnded = true;
                    rowAvailable = false;
                    finishResult();
                    return false;
                }
                case PortalSuspended ignored -> {
                    if (onPortalSuspended()) {
                        continue; // a fresh Execute was issued; keep reading rows
                    }
                    resultEnded = true;
                    rowAvailable = false;
                    finishResult();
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
        return RowExposure.currentRow(rowAvailable, row);
    }

    @Override
    public RowMetadata metadata() {
        return metadata;
    }

    @Override
    public @Nullable ResultSummary summary() {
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
     * Ends the current result. Reads the one message that follows it, which decides whether the
     * execution is over: a {@code ReadyForQuery} releases the connection exactly as before, while a
     * further {@code RowDescription} or {@code CommandComplete} means a multi-statement execution
     * has another result and the connection stays busy until it is read or the stream is closed.
     *
     * <p>The read costs nothing extra. A single-statement execution's next message is the
     * {@code ReadyForQuery} the drain would have consumed anyway, and the simple-query protocol
     * sends every result before that, so nothing blocks that would not have.
     */
    private void finishResult() {
        if (released || pending != null) {
            return;
        }
        if (!multipleResultsPossible()) {
            completeAndRelease();
            return;
        }
        while (true) {
            BackendMessage message = pull();
            switch (message) {
                case ReadyForQuery ready -> {
                    readyForQuerySeen = true;
                    finalStatus = ready.status();
                    completeAndRelease();
                    return;
                }
                case RowDescription description -> {
                    pending = new Pending(SimpleRowMetadata.of(description), null);
                    return;
                }
                case CommandComplete complete -> {
                    pending = new Pending(SimpleRowMetadata.EMPTY, SimpleResultSummary.of(complete));
                    return;
                }
                case EmptyQueryResponse ignored -> {
                    pending = new Pending(SimpleRowMetadata.EMPTY, SimpleResultSummary.emptyQuery());
                    return;
                }
                case ErrorResponse error -> {
                    // A later statement failed. Keep the first error and drain the rest: the caller
                    // sees it when the cycle ends, not as a broken connection (analysis-004 F1).
                    if (drainError == null) {
                        drainError = PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
                    }
                }
                default -> {
                    // Not the head of a result this stream can walk onto: a COPY response from a
                    // later statement of the string is the realistic case. Finish the cycle the way
                    // it was always finished -- drain and release -- rather than call the connection
                    // broken over a message that is legal here.
                    refuseCopyIn(message);
                    completeAndRelease();
                    return;
                }
            }
        }
    }

    /** The CopyFail reason for a COPY FROM STDIN met where no copy stream was opened for it. */
    static final String UNEXPECTED_COPY_IN = "COPY FROM STDIN is not supported here; use the copy-in API";

    /** A result the stream has seen the head of but not yet moved onto. */
    private record Pending(RowMetadata metadata, @Nullable ResultSummary summary) {}

    /**
     * Whether this executor's cycle can carry more than one result, which decides whether
     * {@link #finishResult()} reads ahead. Only the simple query protocol can: one {@code Query}
     * runs every statement in the string. An extended-protocol {@code Execute} yields exactly one
     * result, and in fetch-size mode its {@code Sync} is deferred, so reading ahead there would
     * block for a message the driver has not yet asked the server for.
     */
    protected boolean multipleResultsPossible() {
        return false;
    }

    @Override
    public final boolean nextResult() {
        if (closed || !multipleResultsPossible()) {
            return false;
        }
        while (!resultEnded) {
            next(); // discard the rest of the current result, as close() would
        }
        if (pending == null) {
            finishResult(); // reached only when the current result ended without one being read yet
        }
        Pending next = pending;
        if (next == null) {
            return false; // ReadyForQuery: the execution is over and the connection is released
        }
        pending = null;
        metadata = next.metadata();
        summary = next.summary();
        resultEnded = next.summary() != null;
        rowAvailable = false;
        row = !resultEnded ? new SimpleRow(metadata, connection) : null;
        if (resultEnded) {
            finishResult(); // a row-less result: look ahead again so a third result is not missed
        }
        return true;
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
            onCloseHook.run();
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
     * The per-value cap ({@link RowExposure#checkValueLengths}); on violation the result is drained
     * to ReadyForQuery first, so the connection is released clean and stays usable.
     */
    private void checkValueLengths(DataRow dataRow) {
        RowExposure.checkValueLengths(sizeLimits, dataRow, () -> {
            resultEnded = true;
            rowAvailable = false;
            completeAndRelease();
        });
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
            } else {
                refuseCopyIn(message);
            }
        }
    }

    /**
     * Answers a {@code CopyInResponse} from a later statement of the string with {@code CopyFail}.
     * The server is then waiting for data, so reading on would hang until {@code socketTimeout};
     * its error arrives in the drain like any other trailing statement's.
     */
    private void refuseCopyIn(BackendMessage message) {
        if (message instanceof CopyInResponse) {
            channel.send(new CopyFail(UNEXPECTED_COPY_IN));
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
