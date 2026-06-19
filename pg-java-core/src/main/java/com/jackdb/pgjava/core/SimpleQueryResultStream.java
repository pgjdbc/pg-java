package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.DataRow;
import com.jackdb.pgjava.protocol.message.EmptyQueryResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.NoticeResponse;
import com.jackdb.pgjava.protocol.message.NotificationResponse;
import com.jackdb.pgjava.protocol.message.ParameterStatus;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import com.jackdb.pgjava.protocol.message.RowDescription;

/**
 * A pull-based result cursor over the simple-query protocol (ADR-0005): {@code next()}
 * reads exactly enough off the wire to produce the next row; the full result set is never
 * buffered.
 *
 * <p>For now this exposes the first result of a (possibly multi-statement) simple query;
 * {@link #close()} drains any remaining results through {@code ReadyForQuery} and releases
 * the connection (the connection-busy contract). Async messages (notices, notifications,
 * parameter status) are routed to the listener at any valid point (ADR-0007).
 */
final class SimpleQueryResultStream implements PgResultStream {

    private final WireChannel channel;
    private final PgConnectionListener listener;
    private final Runnable onClosed;

    private SimpleRow row;
    private RowMetadata metadata = SimpleRowMetadata.EMPTY;
    private ResultSummary summary;
    private boolean resultEnded;
    private boolean readyForQuerySeen;
    private boolean closed;

    SimpleQueryResultStream(WireChannel channel, PgConnectionListener listener, Runnable onClosed) {
        this.channel = channel;
        this.listener = listener;
        this.onClosed = onClosed;
        prime();
        // The row binds to the metadata resolved by prime() (set once RowDescription arrives).
        this.row = new SimpleRow(metadata);
    }

    /** Reads up to the first row, the result tag, or an error. */
    private void prime() {
        while (true) {
            BackendMessage message = pull();
            switch (message) {
                case RowDescription description -> {
                    metadata = SimpleRowMetadata.of(description);
                    return;
                }
                case CommandComplete complete -> {
                    summary = SimpleResultSummary.of(complete);
                    resultEnded = true;
                    return;
                }
                case EmptyQueryResponse ignored -> {
                    summary = SimpleResultSummary.emptyQuery();
                    resultEnded = true;
                    return;
                }
                case ErrorResponse error -> {
                    drainToReadyForQuery();
                    throw PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
                }
                default -> throw unexpected(message);
            }
        }
    }

    @Override
    public boolean next() {
        if (closed || resultEnded) {
            return false;
        }
        while (true) {
            BackendMessage message = pull();
            switch (message) {
                case DataRow dataRow -> {
                    row.update(dataRow);
                    return true;
                }
                case CommandComplete complete -> {
                    summary = SimpleResultSummary.of(complete);
                    resultEnded = true;
                    return false;
                }
                case ErrorResponse error -> {
                    resultEnded = true;
                    drainToReadyForQuery();
                    throw PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
                }
                default -> throw unexpected(message);
            }
        }
    }

    @Override
    public Row currentRow() {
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
        drainToReadyForQuery();
        onClosed.run();
    }

    /** Reads (and discards) any remaining messages through ReadyForQuery. */
    private void drainToReadyForQuery() {
        while (!readyForQuerySeen) {
            BackendMessage message = pull();
            if (message instanceof ReadyForQuery) {
                readyForQuerySeen = true;
            }
            // Any extra results, rows, or a later error are discarded during drain.
        }
    }

    /** Returns the next message, routing async notices/notifications/parameter status to the listener. */
    private BackendMessage pull() {
        while (true) {
            BackendMessage message = channel.next();
            switch (message) {
                case NoticeResponse notice -> listener.onNotice(ServerErrors.toNotice(notice.fields()));
                case ParameterStatus status -> listener.onParameterStatus(status.name(), status.value());
                case NotificationResponse notification ->
                    listener.onNotification(new PgNotification(
                            notification.processId(), notification.channel(), notification.payload()));
                default -> {
                    return message;
                }
            }
        }
    }

    private PgException unexpected(BackendMessage message) {
        return new PgConnectionException("unexpected message in simple-query response: "
                + message.getClass().getSimpleName());
    }
}
