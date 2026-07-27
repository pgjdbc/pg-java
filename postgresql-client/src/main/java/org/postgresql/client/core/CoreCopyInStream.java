package org.postgresql.client.core;

import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.CopyData;
import org.postgresql.client.protocol.message.CopyDone;
import org.postgresql.client.protocol.message.CopyFail;
import org.postgresql.client.protocol.message.CopyInResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.ReadyForQuery;

/** The driver's {@link PgCopyInStream}, batching CopyData into the connection's shared encoder. */
final class CoreCopyInStream implements PgCopyInStream {

    /**
     * Coalesce written chunks into a buffered CopyData batch and flush once this many payload bytes
     * have accumulated, instead of one encode+flush syscall per {@link #write} (N5.7 P6). Bounds the
     * buffered memory while amortizing the flush over many small chunks.
     */
    private static final int FLUSH_THRESHOLD_BYTES = 64 * 1024;

    private final CoreConnection connection;
    private boolean finished;
    // A CopyData batch is open in the shared encoder (beginSend'd, chunks appended, not yet flushed).
    private boolean batchOpen;
    private int pendingBytes;

    CoreCopyInStream(CoreConnection connection) {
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

    @Override
    public void write(byte[] chunk) {
        requireActive();
        appendChunk(chunk);
    }

    @Override
    public void write(byte[] chunk, int offset, int length) {
        if (offset < 0 || length < 0 || offset > chunk.length - length) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + " length=" + length + " chunkLength=" + chunk.length);
        }
        requireActive();
        appendChunk(java.util.Arrays.copyOfRange(chunk, offset, offset + length));
    }

    private void appendChunk(byte[] chunk) {
        WireChannel channel = connection.channelForExecutor();
        if (!batchOpen) {
            channel.beginSend();
            batchOpen = true;
            pendingBytes = 0;
        }
        channel.append(new CopyData(chunk));
        pendingBytes += chunk.length;
        if (pendingBytes >= FLUSH_THRESHOLD_BYTES) {
            channel.flush();
            batchOpen = false;
        }
    }

    @Override
    public long done() {
        requireActive();
        finished = true;
        WireChannel channel = connection.channelForExecutor();
        if (batchOpen) {
            // Piggyback CopyDone on the still-open batch so the trailing chunks flush in one write.
            channel.append(CopyDone.instance());
            channel.flush();
            batchOpen = false;
        } else {
            channel.send(CopyDone.instance());
        }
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

    @Override
    public void fail(String message) {
        requireActive();
        finished = true;
        // Discard any un-flushed CopyData: the abort supersedes it, and send() resets the encoder.
        batchOpen = false;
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
