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
import com.jackdb.pgjava.protocol.message.TransactionStatus;

/**
 * A pull-based result cursor over the simple-query protocol (ADR-0005): {@code next()}
 * reads exactly enough off the wire to produce the next row; the full result set is never
 * buffered.
 *
 * <p>This exposes the first result of a (possibly multi-statement) simple query;
 * {@link #close()} drains any remaining results through {@code ReadyForQuery}, records the
 * final transaction status, and releases the connection (the connection-busy contract).
 * Async messages (notices, notifications, parameter status) are handled at any valid point.
 */
final class SimpleQueryResultStream implements PgResultStream {

    private final CoreConnection connection;
    private final WireChannel channel;

    private SimpleRow row;
    private RowMetadata metadata = SimpleRowMetadata.EMPTY;
    private ResultSummary summary;
    private boolean rowAvailable;
    private boolean resultEnded;
    private boolean readyForQuerySeen;
    private TransactionStatus finalStatus;
    private boolean closed;

    SimpleQueryResultStream(CoreConnection connection, String sql) {
        this.connection = connection;
        this.channel = connection.channelForExecutor();
        prime();
        // The row binds to the metadata resolved by prime() (set once RowDescription arrives).
        this.row = new SimpleRow(metadata, connection);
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
                    resultEnded = true;
                    failAndDrain(error);
                }
                default -> throw unexpected(message);
            }
        }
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
                case ErrorResponse error -> {
                    resultEnded = true;
                    rowAvailable = false;
                    failAndDrain(error);
                }
                default -> throw unexpected(message);
            }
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
        if (connection.isBroken()) {
            return; // a broken connection has nothing left to drain
        }
        try {
            drainToReadyForQuery();
            connection.onQueryComplete(finalStatus != null ? finalStatus : connection.transactionStatus());
        } catch (RuntimeException e) {
            // The socket failed mid-drain; the connection is unusable. Do not rethrow from close():
            // the failure is surfaced via CoreConnection.isBroken().
            connection.markBroken();
        }
    }

    /** Drains to ReadyForQuery and throws the server error (the connection stays reusable). */
    private void failAndDrain(ErrorResponse error) {
        drainToReadyForQuery();
        connection.onQueryComplete(finalStatus != null ? finalStatus : connection.transactionStatus());
        throw PgExceptions.fromServerMessage(ServerErrors.toServerMessage(error.fields()));
    }

    /** Reads (and discards) any remaining messages through ReadyForQuery. */
    private void drainToReadyForQuery() {
        while (!readyForQuerySeen) {
            BackendMessage message = pull();
            if (message instanceof ReadyForQuery ready) {
                readyForQuerySeen = true;
                finalStatus = ready.status();
            }
            // Any extra results, rows, or a later error are discarded during drain.
        }
    }

    /**
     * Returns the next non-async message, routing notices, notifications, and parameter-status
     * reports through the connection so runtime GUC changes are applied to live session state
     * and the event SPI is notified (ADR-0011). These are accepted at any valid protocol point.
     */
    private BackendMessage pull() {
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
            // The server closed or the socket failed: the connection is broken, not reusable.
            connection.markBroken();
            throw e;
        }
    }

    /** A protocol violation: the message stream is out of sync, so the connection is broken. */
    private PgException unexpected(BackendMessage message) {
        connection.markBroken();
        return new PgConnectionException("unexpected message in simple-query response: "
                + message.getClass().getSimpleName());
    }
}
