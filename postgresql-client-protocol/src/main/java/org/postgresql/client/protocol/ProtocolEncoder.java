package org.postgresql.client.protocol;

import org.postgresql.client.protocol.buffer.PgWriteBuffer;
import org.postgresql.client.protocol.framing.FrameWriter;
import org.postgresql.client.protocol.message.FrontendMessage;

/**
 * The sans-I/O frontend encode facade: turns typed {@link FrontendMessage} values into
 * bytes ready for a transport to write.
 *
 * <p>Messages are appended with {@link #write(FrontendMessage)}; several can be
 * accumulated into a single buffer before flushing, which is how extended-query
 * sequences and pipelining batch messages (for example Parse/Bind/Describe/Execute/Sync)
 * into one write. {@link #reset()} clears the buffer for reuse (ADR-0008).
 *
 * <p>Not thread-safe; one encoder per connection, single-threaded per use (ADR-0005).
 */
public final class ProtocolEncoder {

    /** Creates an empty instance; a connection builds one and reuses it across sends. */
    public ProtocolEncoder() {}

    private final FrameWriter writer = new FrameWriter();

    /** Appends a message to the buffer. */
    public ProtocolEncoder write(FrontendMessage message) {
        message.encode(writer);
        return this;
    }

    /** Appends several messages, in order. */
    public ProtocolEncoder writeAll(FrontendMessage... messages) {
        for (FrontendMessage message : messages) {
            write(message);
        }
        return this;
    }

    /** Returns a copy of the bytes accumulated so far. */
    public byte[] toByteArray() {
        return writer.toByteArray();
    }

    /** The number of bytes accumulated so far (before the next {@link #reset()}/flush). */
    public int pendingBytes() {
        return writer.buffer().length();
    }

    /**
     * Drains the accumulated bytes to {@code sink} without the {@link #toByteArray()} copy; the
     * sink must consume them before the next {@link #write} or {@link #reset()}. Lets a connection
     * flush an encoded batch straight to its transport.
     */
    public void drainTo(PgWriteBuffer.Sink sink) {
        writer.buffer().drainTo(sink);
    }

    /** Clears the accumulated bytes for reuse. */
    public void reset() {
        writer.reset();
    }

    /**
     * Rolls the accumulated bytes back to {@code mark} (a prior {@link #pendingBytes()} value taken
     * at a message boundary), discarding only the messages appended after it -- including a message
     * left half-encoded by a {@link #write} that threw. Lets a pipelined caller drop one failed
     * unit's bytes while keeping earlier queued messages intact (ADR-0019).
     */
    public void truncateTo(int mark) {
        writer.truncateTo(mark);
    }

    /**
     * Scrubs the accumulated bytes (through the buffer's full capacity) rather than merely dropping
     * them, so a flushed auth secret does not linger in the reusable buffer (ADR-0010, F10).
     */
    public void zeroize() {
        writer.buffer().zeroize();
    }

    /** Encodes a single message to a fresh byte array. */
    public static byte[] encode(FrontendMessage message) {
        return message.toByteArray();
    }
}
