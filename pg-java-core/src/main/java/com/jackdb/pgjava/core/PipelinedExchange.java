package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.FrontendMessage;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import com.jackdb.pgjava.protocol.message.Sync;
import com.jackdb.pgjava.protocol.message.TransactionStatus;

/**
 * The windowed pipelining engine shared by the batch facade ({@link CoreConnection#executeBatch},
 * N5.2) and the general pipeline (ADR-0019): extended-protocol messages accumulate in the
 * connection's outbound buffer ({@link WireChannel#append}) and are flushed in windows bounded by
 * an item count and a byte budget, so the client never writes unboundedly while responses back up
 * (the pipelining deadlock). Each Sync-terminated window/section is drained to its ReadyForQuery
 * with first-error-wins capture; per-message handling (counting batch CommandCompletes, buffering
 * pipeline rows) is the facade's business, supplied as a {@link SectionSink}.
 */
final class PipelinedExchange {

    /**
     * Per-window byte budget for a pipelined batch: a window closes early once its bound parameter
     * bytes reach this, so a batch of a few huge parameters cannot balloon the outbound buffer or
     * fill both socket buffers before we read (the pipelining deadlock). A window always holds at
     * least one item even if that item alone exceeds the budget. Safe at this size only because
     * batch responses are row-free (BindComplete/CommandComplete); a facade whose statements
     * return rows must use a budget that fits kernel socket buffers instead (ADR-0019).
     */
    static final long BATCH_WINDOW_BYTE_BUDGET = 8L * 1024 * 1024;

    /**
     * Per-window byte budget for the general pipeline ({@link PgPipeline}), sized to fit kernel
     * socket buffers: pipeline statements may return rows, which the server streams immediately,
     * so a blind write larger than the combined socket buffers can deadlock against the unread
     * response backlog. 64 KiB always completes; the batch's larger budget is safe only because
     * batch responses are row-free (ADR-0019).
     */
    static final long PIPELINE_WINDOW_BYTE_BUDGET = 64L * 1024;

    /** The ReadyForQuery status and any error (server or client-detected) captured for one section. */
    record Section(TransactionStatus status, PgServerMessage error) {}

    /**
     * Routes one non-terminal backend message while a section drains. Returns a client-detected
     * error to record for the section, or {@code null}; the engine keeps the first error only.
     * {@code errored} reports whether the section already has one, so a sink can skip work (e.g.
     * stop recording update counts) once the section has failed.
     */
    interface SectionSink {
        PgServerMessage onMessage(BackendMessage message, boolean errored);
    }

    private final CoreConnection connection;
    private final WireChannel channel;
    private final long byteBudget;

    PipelinedExchange(CoreConnection connection, long byteBudget) {
        this.connection = connection;
        this.channel = connection.channel();
        this.byteBudget = byteBudget;
    }

    /** Starts a window: resets the outbound buffer for appends. */
    void beginWindow() {
        channel.beginSend();
    }

    /** Appends one message to the window (buffered; nothing is written to the socket yet). */
    void append(FrontendMessage message) {
        channel.append(message);
    }

    /**
     * Whether the window is full: {@code items} reached the count limit or the buffered bytes
     * reached the byte budget. The budget bounds the whole encoded window (framing included), and
     * callers check it only after appending an item, so a window always makes progress even when a
     * single item exceeds the budget on its own.
     */
    boolean windowFull(int items, int windowLimit) {
        return items >= windowLimit || channel.pendingBytes() >= byteBudget;
    }

    /**
     * Whether the buffered window reached the byte budget alone (no item-count limit). The general
     * pipeline flushes purely by bytes -- it has no per-window item cap -- so it checks this instead
     * of comparing {@link #PIPELINE_WINDOW_BYTE_BUDGET} against the channel by hand.
     */
    boolean windowFull() {
        return channel.pendingBytes() >= byteBudget;
    }

    /** Terminates the window with a Sync and writes it to the socket. */
    void syncAndFlush() {
        channel.append(Sync.instance());
        channel.flush();
    }

    /**
     * Writes the buffered window to the socket <em>without</em> a Sync, so a caller streaming one long
     * Sync section (e.g. a large heterogeneous batch) can bound its outbound buffer across several
     * windows while staying inside a single implicit transaction. Nothing commits -- commit happens only
     * at the terminating {@link #syncAndFlush}. The caller must {@link #beginWindow} again before the next
     * append. Safe without reading responses only for row-free sections (the server's tiny replies never
     * fill its send buffer); a row-returning section must Sync or drain instead (ADR-0019).
     */
    void flush() {
        channel.flush();
    }

    /**
     * Reads one Sync-terminated section to its ReadyForQuery. The first ErrorResponse is captured
     * (the server discards the section's remaining messages until the Sync); every other
     * non-terminal message goes to {@code sink}, whose returned client-detected error is likewise
     * kept first-wins. Always returns at ReadyForQuery, so the connection is protocol-aligned for
     * the next window regardless of failure.
     */
    Section readSection(SectionSink sink) {
        PgServerMessage error = null;
        while (true) {
            BackendMessage message = connection.pullNonAsync();
            switch (message) {
                case ErrorResponse failure -> {
                    if (error == null) {
                        error = ServerErrors.toServerMessage(failure.fields());
                    }
                }
                case ReadyForQuery ready -> {
                    return new Section(ready.status(), error);
                }
                default -> {
                    PgServerMessage clientError = sink.onMessage(message, error != null);
                    if (error == null) {
                        error = clientError;
                    }
                }
            }
        }
    }
}
