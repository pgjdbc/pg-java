package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.EmptyQueryResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.RowDescription;

/**
 * A pull cursor over the simple-query protocol (ADR-0005): {@code next()} reads exactly enough
 * off the wire to produce the next row; the full result set is never buffered. Exposes the first
 * result of a (possibly multi-statement) simple query; {@link #close()} drains the rest through
 * {@code ReadyForQuery}. The shared cursor mechanics live in {@link PullResultStream}.
 */
final class SimpleQueryResultStream extends PullResultStream {

    SimpleQueryResultStream(CoreConnection connection, String sql, Runnable onCloseHook) {
        super(connection, onCloseHook);
        start();
    }

    @Override
    protected void prime() {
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
}
