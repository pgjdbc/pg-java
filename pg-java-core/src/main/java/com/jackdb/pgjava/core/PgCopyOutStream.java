package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.CopyData;
import com.jackdb.pgjava.protocol.message.CopyDone;
import com.jackdb.pgjava.protocol.message.CopyOutResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;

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
    public byte[] readChunk() {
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
                case CommandComplete ignored -> {
                    /* read on to ReadyForQuery */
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
            connection.markBroken();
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
