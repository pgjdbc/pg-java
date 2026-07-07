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
 *
 * <p>A named prepared statement is already described at prepare time, so its execute skips the portal
 * Describe (task 1): the constructor is handed the statement's execute-time metadata, no
 * RowDescription arrives, and priming reads only up to BindComplete before handing rows to the
 * cursor.
 */
final class ExtendedQueryResultStream extends PullResultStream {

    private final int fetchSize;
    private final boolean describeSkipped;
    private boolean syncSent;

    /** The unnamed fast path: a portal Describe was sent, so the metadata comes from a RowDescription. */
    ExtendedQueryResultStream(CoreConnection connection, int fetchSize, Runnable onCloseHook) {
        this(connection, fetchSize, onCloseHook, null);
    }

    /**
     * The named prepared path: no portal Describe was sent (task 1), so {@code preparedMetadata} seeds
     * the result metadata and priming stops at BindComplete instead of waiting for a RowDescription.
     */
    ExtendedQueryResultStream(
            CoreConnection connection, int fetchSize, Runnable onCloseHook, RowMetadata preparedMetadata) {
        super(connection, onCloseHook);
        this.fetchSize = fetchSize;
        this.syncSent = fetchSize <= 0; // the unbounded path sent Sync with the request
        this.describeSkipped = preparedMetadata != null;
        if (preparedMetadata != null) {
            this.metadata = preparedMetadata;
        }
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
        if (describeSkipped) {
            primeWithoutDescribe();
        } else {
            primeWithDescribe();
        }
    }

    private void primeWithDescribe() {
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

    /**
     * Priming for the named prepared path (task 1): the metadata is already seeded from the statement,
     * so no Describe was sent and no RowDescription/NoData will arrive. Read the BindComplete ack, then
     * either hand the rows to the cursor (result columns exist) or read on to the CommandComplete for a
     * command-only statement -- mirroring how the Describe path treats RowDescription vs NoData.
     */
    private void primeWithoutDescribe() {
        while (true) {
            BackendMessage message = pull();
            switch (message) {
                case BindComplete ignored -> {
                    if (metadata.columnCount() > 0) {
                        return; // rows follow; the cursor's next() reads them
                    }
                    // no result columns: the Execute reports CommandComplete next; keep reading to it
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
