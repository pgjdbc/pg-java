package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.BindComplete;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.EmptyQueryResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.NoData;
import com.jackdb.pgjava.protocol.message.ParseComplete;
import com.jackdb.pgjava.protocol.message.RowDescription;

/**
 * A pull cursor over the extended query protocol (ADR-0005, ADR-0012). The caller has already
 * sent Parse/Bind/Describe/Execute/Sync for the unnamed statement and portal; this consumes the
 * ParseComplete and BindComplete acknowledgements, the portal's RowDescription (or NoData), and
 * then the rows. The shared cursor mechanics live in {@link PullResultStream}.
 */
final class ExtendedQueryResultStream extends PullResultStream {

    ExtendedQueryResultStream(CoreConnection connection) {
        super(connection);
        start();
    }

    @Override
    protected void prime() {
        while (true) {
            BackendMessage message = pull();
            switch (message) {
                case ParseComplete ignored -> {
                    // statement parsed; keep reading
                }
                case BindComplete ignored -> {
                    // portal bound; keep reading
                }
                case RowDescription description -> {
                    metadata = SimpleRowMetadata.of(description);
                    return;
                }
                case NoData ignored -> {
                    // no result columns; the Execute will report CommandComplete next
                    metadata = SimpleRowMetadata.EMPTY;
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
