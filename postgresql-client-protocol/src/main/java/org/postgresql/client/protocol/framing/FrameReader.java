package org.postgresql.client.protocol.framing;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.protocol.ProtocolException;

/**
 * Incremental, sans-I/O frame splitter for the PostgreSQL protocol.
 *
 * <p>Bytes are appended with {@link #feed(byte[])} as they arrive from a transport;
 * complete frames are then pulled with {@link #nextTypedFrame()} (regular messages,
 * type byte plus length prefix) or {@link #nextTypelessFrame()} (startup-phase
 * messages, length prefix only). A pull returns {@code null} when not enough bytes
 * have arrived yet, so callers loop feed/poll without worrying about message
 * boundaries falling inside a network read.
 *
 * <p>The 4-byte length prefix is validated and checked against the optional
 * {@code maxMessageLength} <em>before</em> the body is awaited or buffered, so an
 * oversized or malformed length fails fast instead of accumulating gigabytes
 * (ADR-0008). The default cap is {@link #DEFAULT_MAX_MESSAGE_LENGTH}; {@link #UNLIMITED}
 * is an explicit opt-out.
 *
 * <p>Not thread-safe; a reader belongs to a single connection used by one thread at
 * a time (ADR-0005).
 */
public final class FrameReader {

    /** Sentinel for no message-length limit. */
    public static final long UNLIMITED = 0L;

    /**
     * Default cap when none is specified: the largest message a server builds. A message body lives
     * in a StringInfo, whose data stays under MaxAllocSize ({@code 0x3FFFFFFF}), and the length
     * prefix counts its own four bytes. This bounds the accumulation-buffer memory-exhaustion vector
     * so an unconfigured connection is not unlimited.
     */
    public static final long DEFAULT_MAX_MESSAGE_LENGTH = 0x3FFFFFFEL + 4;

    /** The largest array length every JVM allocates; {@code Integer.MAX_VALUE} is refused by some. */
    private static final int MAX_ARRAY_LENGTH = Integer.MAX_VALUE - 8;

    private static final int DEFAULT_CAPACITY = 8192;

    /** Capacity above which a fully-consumed buffer is released back down (ADR-0008, A7-F7). */
    private static final int SHRINK_THRESHOLD = 1 << 20;

    /** Capacity a shrunk buffer is reset to: room for one bulk read plus a partial frame. */
    private static final int SHRINK_TO_CAPACITY = 64 * 1024;

    /**
     * Minimum writable window guaranteed before a {@link #fillFrom} read, so a single socket read
     * can pull a large chunk in one syscall rather than one read per {@code DEFAULT_CAPACITY}. Sized
     * to amortize syscall overhead on bulk result streams without bloating an idle connection.
     */
    private static final int MIN_READ_CHUNK = 32 * 1024;

    private final long maxMessageLength;
    // maxMessageLength, or a tighter limit set for a phase of the connection (see limitMessageLength).
    private long messageLengthLimit;
    private byte[] buf;
    private int start;
    private int end;
    // A reused frame for the decode hot path (task 2): nextTypedFrameReused re-points and returns it,
    // so a steady-state connection allocates no Frame (nor its PgReadBuffer) per backend message.
    private final Frame reusableFrame = new Frame();

    public FrameReader() {
        this(DEFAULT_MAX_MESSAGE_LENGTH);
    }

    /**
     * @param maxMessageLength the largest permitted value of the 4-byte length
     *     prefix (which counts itself plus the payload, but not the type byte), or
     *     {@link #UNLIMITED} for no limit
     */
    public FrameReader(long maxMessageLength) {
        if (maxMessageLength < 0) {
            throw new IllegalArgumentException("maxMessageLength must be >= 0: " + maxMessageLength);
        }
        this.maxMessageLength = maxMessageLength;
        this.messageLengthLimit = maxMessageLength;
        this.buf = new byte[DEFAULT_CAPACITY];
    }

    /** Applies {@code limit} on top of the configured maximum until {@link #clearMessageLengthLimit()}. */
    public void limitMessageLength(long limit) {
        messageLengthLimit = maxMessageLength == UNLIMITED ? limit : Math.min(maxMessageLength, limit);
    }

    /** Restores the configured maximum message length. */
    public void clearMessageLengthLimit() {
        messageLengthLimit = maxMessageLength;
    }

    public void feed(byte[] data) {
        feed(data, 0, data.length);
    }

    public void feed(byte[] data, int offset, int length) {
        if (offset < 0 || length < 0 || offset > data.length - length) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + " length=" + length + " dataLength=" + data.length);
        }
        ensureWritable(length);
        System.arraycopy(data, offset, buf, end, length);
        end += length;
    }

    /** Supplies bytes straight into the accumulation buffer, avoiding a staging copy. */
    @FunctionalInterface
    public interface Filler {
        /**
         * Reads up to {@code length} bytes into {@code dst} starting at {@code offset}, returning the
         * count read, {@code 0} if none were available, or a negative value at end of stream. Mirrors
         * {@link java.io.InputStream#read(byte[], int, int)} so a transport's read can be passed directly.
         */
        int fill(byte[] dst, int offset, int length);
    }

    /**
     * Reads bytes directly from {@code filler} into the accumulation buffer, avoiding the
     * userspace staging copy a {@link #feed} caller incurs (the transport would otherwise read
     * into its own array and then copy it in here). Guarantees at least {@link #MIN_READ_CHUNK}
     * writable bytes first (compacting consumed space, then growing only if needed), and offers
     * the whole writable tail so one read can pull a large chunk. Returns the filler's result:
     * bytes read, {@code 0}, or its negative end-of-stream sentinel.
     *
     * <p>Buffer-lifetime contract is unchanged from {@link #feed}: a previously returned
     * {@link Frame} views this same array and may be relocated by the compact/grow here, so callers
     * must have finished with the prior frame before reading more (the transient-row rule, ADR-0005).
     */
    public int fillFrom(Filler filler) {
        ensureWritable(MIN_READ_CHUNK);
        int n = filler.fill(buf, end, buf.length - end);
        if (n > 0) {
            end += n;
        }
        return n;
    }

    /** Number of buffered bytes not yet consumed by a frame. */
    public int available() {
        return end - start;
    }

    /** The current accumulation-buffer capacity in bytes (for tests and diagnostics). */
    public int capacity() {
        return buf.length;
    }

    /**
     * Releases an oversized accumulation buffer once it is fully consumed, so a single large message
     * does not pin its capacity for the connection's lifetime (ADR-0008, A7-F7). A no-op unless the
     * buffer is empty (no partially-read frame pending) and has grown past {@link #SHRINK_THRESHOLD};
     * call when the connection returns to idle (after ReadyForQuery).
     */
    public void shrinkIfIdle() {
        if (start == end && buf.length > SHRINK_THRESHOLD) {
            buf = new byte[SHRINK_TO_CAPACITY];
            start = 0;
            end = 0;
        }
    }

    /**
     * Pulls the next complete typed frame as a fresh {@link Frame}, or {@code null} if more bytes are
     * needed. The decode hot path uses {@link #nextTypedFrameReused()} instead.
     */
    public @Nullable Frame nextTypedFrame() {
        Frame frame = new Frame();
        return fill(true, frame) ? frame : null;
    }

    /** Pulls the next complete typeless (startup-phase) frame as a fresh {@link Frame}, or {@code null}. */
    public @Nullable Frame nextTypelessFrame() {
        Frame frame = new Frame();
        return fill(false, frame) ? frame : null;
    }

    /**
     * Pulls the next complete typed frame into a reused {@link Frame} instance, or {@code null} if more
     * bytes are needed (task 2). The returned frame -- and any {@link Frame#payloadReader()} taken from
     * it -- is valid only until the next pull; the decoder consumes it synchronously.
     */
    public @Nullable Frame nextTypedFrameReused() {
        return fill(true, reusableFrame) ? reusableFrame : null;
    }

    /** Frames the next complete message into {@code into}, or returns {@code false} if more bytes are needed. */
    private boolean fill(boolean typed, Frame into) {
        int headerLength = typed ? 5 : 4;
        if (available() < headerLength) {
            return false;
        }
        int lengthOffset = typed ? start + 1 : start;
        int length = readInt(lengthOffset);
        if (length < 4) {
            throw new ProtocolException("invalid frame length prefix: " + length);
        }
        if (messageLengthLimit != UNLIMITED && length > messageLengthLimit) {
            throw new ProtocolException("frame length " + length + " exceeds max message length " + messageLengthLimit);
        }
        // Compute in long: a typed frame with length 0x7FFFFFFF would overflow (1 + MAX_VALUE) to a
        // negative int, bypassing the short-read guard below and allocating a ~2 GiB payload from a
        // 5-byte header (reachable only under UNLIMITED, where the cap check above does not fire).
        long frameLength = (long) (typed ? 1 : 0) + length;
        if (frameLength > Integer.MAX_VALUE) {
            throw new ProtocolException("frame length " + length + " is too large to buffer");
        }
        if (available() < frameLength) {
            return false;
        }
        int payloadLength = length - 4;
        int payloadStart = start + headerLength;
        byte type = typed ? buf[start] : 0;
        start += (int) frameLength; // <= available() <= Integer.MAX_VALUE, so the cast is safe
        // Point the frame at a view into the shared accumulation buffer rather than copying the payload
        // out. The bytes stay valid until the next feed() (which may compact/grow buf); every decoder
        // copies out what it retains, and DataRow's row views follow the transient-row contract
        // (ADR-0005). See Frame's class doc.
        into.set(typed, type, buf, payloadStart, payloadLength);
        return true;
    }

    private int readInt(int offset) {
        return (buf[offset] & 0xFF) << 24
                | (buf[offset + 1] & 0xFF) << 16
                | (buf[offset + 2] & 0xFF) << 8
                | (buf[offset + 3] & 0xFF);
    }

    private void ensureWritable(int additional) {
        // Compare as (additional <= buf.length - end) so end+additional cannot overflow int near
        // 2 GiB and wrongly report the buffer has room (analysis-013 F14); buf.length >= end holds.
        if (additional <= buf.length - end) {
            return;
        }
        // Reclaim space consumed by already-emitted frames before growing.
        int used = available();
        if (start > 0) {
            System.arraycopy(buf, start, buf, 0, used);
            start = 0;
            end = used;
        }
        if (additional <= buf.length - end) {
            return;
        }
        byte[] grown = new byte[grownCapacity(buf.length, (long) end + additional)];
        System.arraycopy(buf, 0, grown, 0, end);
        buf = grown;
    }
    /** Doubles {@code capacity} until it holds {@code needed}, never past what the JVM allocates. */
    static int grownCapacity(int capacity, long needed) {
        if (needed > MAX_ARRAY_LENGTH) {
            throw new ProtocolException("frame buffer would exceed " + MAX_ARRAY_LENGTH + " bytes");
        }
        long newCapacity = Math.max(capacity, 1);
        while (newCapacity < needed) {
            newCapacity = Math.min(newCapacity * 2, MAX_ARRAY_LENGTH);
        }
        return (int) newCapacity;
    }
}
