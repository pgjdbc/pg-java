package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.CopyData;
import org.postgresql.client.protocol.message.CopyDone;
import org.postgresql.client.protocol.message.CopyOutResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.ReadyForQuery;

/**
 * A pull stream over {@code COPY ... TO STDOUT} (Phase 17): {@link #readChunk()} returns the next
 * raw CopyData chunk, or {@code null} at the end of the copy. Each chunk is bounded by the
 * connection's pre-read message-size limit (ADR-0008), so an oversized chunk fails fast rather
 * than over-allocating. {@link #close()} drains any remaining data and releases the connection.
 */
public final class PgCopyOutStream implements AutoCloseable {

    private final CoreConnection connection;
    private boolean ended;
    private boolean closed;
    private long handledRowCount;

    PgCopyOutStream(CoreConnection connection) {
        this.connection = connection;
        prime();
    }

    private void prime() {
        while (true) {
            BackendMessage message = connection.pullNonAsync();
            switch (message) {
                case CopyOutResponse ignored -> {
                    return;
                }
                case ErrorResponse error -> failAndDrain(error);
                default -> throw unexpected(message);
            }
        }
    }

    /** The next chunk of COPY data, or {@code null} once the copy is complete. */
    public byte @Nullable [] readChunk() {
        if (ended) {
            return null;
        }
        while (true) {
            BackendMessage message = connection.pullNonAsync();
            switch (message) {
                case CopyData data -> {
                    return data.data();
                }
                case CopyDone ignored -> {
                    /* data finished; read CommandComplete then RFQ */
                }
                case CommandComplete complete -> {
                    // The COPY tag (e.g. "COPY 3") carries the row count; keep it for callers.
                    handledRowCount = complete.hasAffectedRows() ? complete.affectedRows() : 0;
                }
                case ReadyForQuery ready -> {
                    ended = true;
                    connection.onQueryComplete(ready.status());
                    return null;
                }
                case ErrorResponse error -> failAndDrain(error);
                default -> throw unexpected(message);
            }
        }
    }

    /**
     * The number of rows the server reported for the copy (from the {@code COPY n} tag), available
     * once the stream has been fully drained; {@code 0} before completion.
     */
    public long handledRowCount() {
        return handledRowCount;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (ended || connection.isBroken()) {
            return;
        }
        try {
            // Discard any remaining chunks through ReadyForQuery.
            while (readChunk() != null) {
                // drain
            }
        } catch (RuntimeException e) {
            // A server error seen while draining was already synced to ReadyForQuery and released
            // the connection (failAndDrain), leaving it reusable; a transport/protocol failure was
            // marked broken at its site (pullNonAsync/unexpected). close() means the caller is
            // discarding the copy, so the error is dropped and the connection is not re-marked.
        }
    }

    private void failAndDrain(ErrorResponse error) {
        ended = true;
        PgServerMessage serverMessage = ServerErrors.toServerMessage(error.fields());
        while (true) {
            if (connection.pullNonAsync() instanceof ReadyForQuery ready) {
                connection.onQueryComplete(ready.status());
                break;
            }
        }
        throw PgExceptions.fromServerMessage(serverMessage);
    }

    private PgException unexpected(BackendMessage message) {
        connection.markBroken();
        return new PgConnectionException(
                "unexpected message during COPY OUT: " + message.getClass().getSimpleName());
    }
}
