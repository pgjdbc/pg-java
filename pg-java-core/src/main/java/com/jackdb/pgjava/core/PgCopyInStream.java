package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.CommandComplete;
import com.jackdb.pgjava.protocol.message.CopyData;
import com.jackdb.pgjava.protocol.message.CopyDone;
import com.jackdb.pgjava.protocol.message.CopyFail;
import com.jackdb.pgjava.protocol.message.CopyInResponse;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;

/**
 * A write stream over {@code COPY ... FROM STDIN} (Phase 17): {@link #write} sends a raw CopyData
 * chunk, {@link #done()} finishes the copy and returns the row count, and {@link #fail} aborts it
 * with a server error. The connection is busy until the copy finishes or is aborted.
 */
public final class PgCopyInStream implements AutoCloseable {

    private final CoreConnection connection;
    private boolean finished;

    PgCopyInStream(CoreConnection connection) {
        this.connection = connection;
        prime();
    }

    private void prime() {
        while (true) {
            BackendMessage message = connection.pullNonAsync();
            switch (message) {
                case CopyInResponse ignored -> {
                    return;
                }
                case ErrorResponse error -> {
                    finished = true;
                    throw failAndDrain(error);
                }
                default -> throw unexpected(message);
            }
        }
    }

    /** Sends one chunk of COPY payload to the server. */
    public void write(byte[] chunk) {
        requireActive();
        connection.channelForExecutor().send(new CopyData(chunk));
    }

    /** Finishes the copy (CopyDone) and returns the number of rows the server reported. */
    public long done() {
        requireActive();
        finished = true;
        connection.channelForExecutor().send(CopyDone.instance());
        long affectedRows = 0;
        while (true) {
            BackendMessage message = connection.pullNonAsync();
            switch (message) {
                case CommandComplete complete ->
                    affectedRows = complete.hasAffectedRows() ? complete.affectedRows() : 0;
                case ErrorResponse error -> throw failAndDrain(error);
                case ReadyForQuery ready -> {
                    connection.onQueryComplete(ready.status());
                    return affectedRows;
                }
                default -> throw unexpected(message);
            }
        }
    }

    /** Aborts the copy (CopyFail); the server raises an error carrying {@code message}. */
    public void fail(String message) {
        requireActive();
        finished = true;
        connection.channelForExecutor().send(new CopyFail(message));
        while (true) {
            BackendMessage backend = connection.pullNonAsync();
            if (backend instanceof ErrorResponse error) {
                throw failAndDrain(error);
            }
            if (backend instanceof ReadyForQuery ready) {
                connection.onQueryComplete(ready.status());
                return;
            }
        }
    }

    @Override
    public void close() {
        if (finished || connection.isBroken()) {
            return;
        }
        try {
            fail("COPY aborted by client");
        } catch (PgException ignored) {
            // CopyFail raises a server error by design; closing swallows it
        }
    }

    private void requireActive() {
        if (finished) {
            throw new PgException("COPY IN stream is already finished");
        }
    }

    private PgException failAndDrain(ErrorResponse error) {
        finished = true;
        PgServerMessage serverMessage = ServerErrors.toServerMessage(error.fields());
        while (true) {
            if (connection.pullNonAsync() instanceof ReadyForQuery ready) {
                connection.onQueryComplete(ready.status());
                break;
            }
        }
        return PgExceptions.fromServerMessage(serverMessage);
    }

    private PgException unexpected(BackendMessage message) {
        connection.markBroken();
        return new PgConnectionException(
                "unexpected message during COPY IN: " + message.getClass().getSimpleName());
    }
}
