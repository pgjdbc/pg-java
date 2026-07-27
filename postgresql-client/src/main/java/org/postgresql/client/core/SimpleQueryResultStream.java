package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.EmptyQueryResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.RowDescription;

/**
 * A pull cursor over the simple-query protocol (ADR-0005): {@code next()} reads exactly enough
 * off the wire to produce the next row; the full result set is never buffered. Exposes the first
 * results of a (possibly multi-statement) simple query, one at a time: the stream starts on the
 * first and {@link #nextResult()} moves to each later one. {@link #close()} drains the rest through
 * {@code ReadyForQuery}. The shared cursor mechanics live in {@link PullResultStream}.
 */
final class SimpleQueryResultStream extends PullResultStream {

    SimpleQueryResultStream(CoreConnection connection, String sql, @Nullable Runnable onCloseHook) {
        super(connection, onCloseHook);
        start();
    }

    /** One {@code Query} runs every statement in the string, so a cycle can carry several results. */
    @Override
    protected boolean multipleResultsPossible() {
        return true;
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
