package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.FrontendMessage;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.Sync;
import org.postgresql.client.protocol.message.TransactionStatus;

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

    /**
     * Ceiling on the bytes one all-or-nothing section may buffer before it is flushed. The
     * multi-statement batch (ADR-0021) cannot flush a window early without breaking its
     * all-or-nothing contract, so its only choices are to buffer the whole batch or to refuse it.
     * Refusing names the limit and the remedy; the alternative is an OutOfMemoryError with neither,
     * raised while the outbound buffer doubles (audit R4).
     *
     * <p>Scaled to the heap rather than fixed: the point where buffering stops being viable is a
     * property of the JVM it runs in, and a fixed cap would either break a large-heap application
     * that works today or fail to protect a small-heap one. Never below 64 MiB (a batch that small
     * is not the problem this guards) and never above 512 MiB (the buffer doubles as it grows, so
     * the peak is well past that, and the buffer's own length is an int).
     */
    static final long MAX_BUFFERED_SECTION_BYTES =
            maxBufferedSectionBytes(Runtime.getRuntime().maxMemory());

    /** The ceiling for a heap of {@code maxMemory} bytes; package-private for direct unit testing. */
    static long maxBufferedSectionBytes(long maxMemory) {
        long quarterHeap = maxMemory / 4;
        return Math.min(512L * 1024 * 1024, Math.max(64L * 1024 * 1024, quarterHeap));
    }

    /** The ReadyForQuery status and any error (server or client-detected) captured for one section. */
    record Section(TransactionStatus status, @Nullable PgServerMessage error) {}

    /**
     * Routes one non-terminal backend message while a section drains. Returns a client-detected
     * error to record for the section, or {@code null}; the engine keeps the first error only.
     * {@code errored} reports whether the section already has one, so a sink can skip work (e.g.
     * stop recording update counts) once the section has failed.
     */
    interface SectionSink {
        @Nullable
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
     * Whether the buffered, not-yet-flushed section has outgrown {@link #MAX_BUFFERED_SECTION_BYTES}.
     * Only the all-or-nothing paths ask: everything else flushes by window and is bounded already.
     */
    boolean sectionTooLarge() {
        return exceedsSectionCeiling(channel.pendingBytes());
    }

    /** Whether {@code pendingBytes} is past the ceiling; package-private for direct unit testing. */
    static boolean exceedsSectionCeiling(int pendingBytes) {
        return pendingBytes > MAX_BUFFERED_SECTION_BYTES;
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
