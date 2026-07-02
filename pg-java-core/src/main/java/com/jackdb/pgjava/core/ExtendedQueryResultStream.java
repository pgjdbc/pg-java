package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.BindComplete;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.EmptyQueryResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.Execute;
import com.jackdb.pgjava.protocol.message.Flush;
import com.jackdb.pgjava.protocol.message.NoData;
import com.jackdb.pgjava.protocol.message.ParseComplete;
import com.jackdb.pgjava.protocol.message.RowDescription;
import com.jackdb.pgjava.protocol.message.Sync;

/**
 * A pull cursor over the extended query protocol (ADR-0005, ADR-0012). The caller has already
 * sent Parse/Bind/Describe and the first Execute; this consumes the ParseComplete and BindComplete
 * acknowledgements, the portal's RowDescription (or NoData), and then the rows.
 *
 * <p>With a fetch size of 0 the whole result is fetched in one Execute (a trailing Sync was sent
 * with the request). With a positive fetch size, Execute is bounded and the portal is resumed: on
 * each {@code PortalSuspended} a fresh bounded Execute (followed by Flush) is sent, and the
 * deferred Sync is sent at drain time. The shared mechanics live in {@link PullResultStream}.
 */
final class ExtendedQueryResultStream extends PullResultStream {

    private final int fetchSize;
    private boolean syncSent;

    ExtendedQueryResultStream(CoreConnection connection, int fetchSize, Runnable onCloseHook) {
        super(connection, onCloseHook);
        this.fetchSize = fetchSize;
        this.syncSent = fetchSize <= 0; // the unbounded path sent Sync with the request
        start();
    }

    @Override
    protected boolean onPortalSuspended() {
        // Bounded fetch: request the next batch from the unnamed portal and flush to get it.
        channel.send(new Execute("", fetchSize), Flush.instance());
        return true;
    }

    @Override
    protected void ensureSyncSent() {
        if (!syncSent) {
            channel.send(Sync.instance());
            syncSent = true;
        }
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
