package org.postgresql.client.core.transport;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.PgTimeoutException;

/**
 * A blocking {@link Transport} over a Unix-domain socket ({@link SocketChannel} with an
 * {@link UnixDomainSocketAddress}, Java 16+).
 *
 * <p>A connection host that is empty or an absolute path denotes a local socket; the
 * PostgreSQL socket file in a directory is {@code <dir>/.s.PGSQL.<port>}
 * ({@link #postgresSocketPath}). Blocking channel I/O is virtual-thread friendly and
 * does not pin (ADR-0001); writes are guarded by a {@link ReentrantLock}.
 *
 * <p><b>Read timeouts.</b> A {@link SocketChannel} has no {@code SO_TIMEOUT}, and a
 * {@link java.nio.channels.Selector} would pin a virtual thread (its native poll runs inside a
 * {@code synchronized} block), so this transport implements read timeouts itself. With no timeout
 * (the default) the channel stays in blocking mode and {@link #read} is a plain blocking read --
 * immediate and Loom-friendly. When {@link #setReadTimeout} arms a timeout the channel switches to
 * non-blocking and reads poll to a deadline, parking between attempts with
 * {@link LockSupport#parkNanos} (which unmounts a virtual thread rather than pinning it). A timeout
 * is <em>non-destructive</em>: it throws {@link PgTimeoutException} but leaves the channel open and
 * any not-yet-read bytes buffered in the kernel, matching {@code SO_TIMEOUT} so the NOTIFY listener
 * poll tick and bounded {@code isValid} resume on the next read.
 */
@Experimental
public final class UnixSocketTransport implements Transport {

    // Read poll backoff bounds: start tight for low latency on fast local reads, cap the busy-poll
    // rate for long waits (e.g. an idle NOTIFY listener). Writes rarely block, so a fixed park.
    private static final long MIN_READ_POLL_NANOS = 100_000L; // 0.1 ms
    private static final long MAX_READ_POLL_NANOS = 10_000_000L; // 10 ms
    private static final long WRITE_POLL_NANOS = 200_000L; // 0.2 ms

    private final SocketChannel channel;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile long readTimeoutMillis; // 0 = no timeout (channel stays blocking)

    private UnixSocketTransport(SocketChannel channel) {
        this.channel = channel;
    }

    /** Connects to the Unix-domain socket at {@code socketPath}, blocking without a bound. */
    public static UnixSocketTransport connect(Path socketPath) {
        return connect(socketPath, null);
    }

    /**
     * Connects to the Unix-domain socket at {@code socketPath}, bounding the connect by
     * {@code connectTimeout} ({@code null} or non-positive = unbounded blocking connect). A bounded
     * connect drives a non-blocking {@link SocketChannel#finishConnect} to a deadline, parking with
     * {@link LockSupport#parkNanos} (Loom-friendly, no pinning), then restores blocking mode. The
     * out-of-band query cancel uses the bound so a wedged local server -- a full accept backlog --
     * cannot hang the cancel forever (analysis-013 F5); the main connection is unbounded here because
     * its login deadline interrupts the blocking connect through the interruptible channel.
     */
    public static UnixSocketTransport connect(Path socketPath, @Nullable Duration connectTimeout) {
        long timeoutMillis = connectTimeout == null ? 0L : Math.max(0L, connectTimeout.toMillis());
        SocketChannel channel = null;
        try {
            channel = SocketChannel.open(StandardProtocolFamily.UNIX);
            UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketPath);
            if (timeoutMillis == 0L) {
                channel.connect(address); // immediate for a local socket, and Loom-friendly
            } else {
                boundedConnect(channel, address, socketPath, timeoutMillis);
            }
            UnixSocketTransport transport = new UnixSocketTransport(channel);
            channel = null; // ownership transferred; the finally must not close it
            return transport;
        } catch (IOException e) {
            throw new PgConnectionException("failed to connect to unix socket " + socketPath, e);
        } finally {
            closeQuietly(channel);
        }
    }

    /** Drives a non-blocking connect to {@code timeoutMillis}, then restores blocking mode. */
    private static void boundedConnect(
            SocketChannel channel, UnixDomainSocketAddress address, Path socketPath, long timeoutMillis)
            throws IOException {
        channel.configureBlocking(false);
        if (!channel.connect(address)) {
            long deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L;
            long parkNanos = MIN_READ_POLL_NANOS;
            while (!channel.finishConnect()) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    throw new PgTimeoutException(
                            "unix socket connect to " + socketPath + " timed out after " + timeoutMillis + "ms");
                }
                LockSupport.parkNanos(Math.min(parkNanos, remainingNanos));
                parkNanos = Math.min(parkNanos * 2, MAX_READ_POLL_NANOS);
            }
        }
        channel.configureBlocking(true);
    }

    private static void closeQuietly(@Nullable SocketChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ignored) {
                // best-effort cleanup of a half-open connect
            }
        }
    }

    /** The PostgreSQL Unix socket file path for a directory and port: {@code dir/.s.PGSQL.port}. */
    public static Path postgresSocketPath(String directory, int port) {
        return Path.of(directory, ".s.PGSQL." + port);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
        ByteBuffer buf = ByteBuffer.wrap(buffer, offset, length);
        try {
            if (channel.isBlocking()) {
                return channel.read(buf); // no timeout armed: immediate, Loom-friendly blocking read
            }
            return timedRead(buf);
        } catch (IOException e) {
            throw new PgConnectionException("unix socket read failed", e);
        }
    }

    /**
     * Non-blocking read bounded by the armed read timeout: retries until data arrives, EOF is seen,
     * or the deadline passes (then {@link PgTimeoutException}, leaving the channel usable). Parks
     * between attempts with an exponential backoff so a fast read returns promptly while a long
     * wait does not busy-spin.
     */
    private int timedRead(ByteBuffer buf) throws IOException {
        long timeoutMillis = readTimeoutMillis;
        long deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L;
        long parkNanos = MIN_READ_POLL_NANOS;
        while (true) {
            int n = channel.read(buf);
            if (n != 0) {
                return n; // data (>0) or end of stream (-1)
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new PgTimeoutException("unix socket read timed out after " + timeoutMillis + "ms");
            }
            LockSupport.parkNanos(Math.min(parkNanos, remainingNanos));
            parkNanos = Math.min(parkNanos * 2, MAX_READ_POLL_NANOS);
        }
    }

    @Override
    public void write(byte[] data, int offset, int length) {
        writeLock.lock();
        try {
            ByteBuffer buffer = ByteBuffer.wrap(data, offset, length);
            while (buffer.hasRemaining()) {
                // In blocking mode write() returns >0 and never parks. In non-blocking mode (a read
                // timeout is armed) it can return 0 when the send buffer is full, so park briefly to
                // avoid a busy-spin under write backpressure.
                if (channel.write(buffer) == 0) {
                    LockSupport.parkNanos(WRITE_POLL_NANOS);
                }
            }
        } catch (IOException e) {
            // A failed write breaks the connection: close the channel so isOpen() reports it and the
            // owning CoreConnection registers as broken (not silently reusable by a pool).
            close();
            throw new PgConnectionException("unix socket write failed", e);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public void flush() {
        // writes go straight to the channel; nothing is buffered here
    }

    @Override
    public void writeAndFlush(byte[] data, int offset, int length) {
        // No buffering: the write already reaches the channel, and flush() is a no-op, so this is just
        // the locked write (mirrors the socket transports' single-lock combined path).
        write(data, offset, length);
    }

    /**
     * Arms (or clears) the read timeout. A positive timeout switches the channel to non-blocking so
     * {@link #read} can bound the wait; {@code null}/zero clears it and restores blocking reads.
     */
    @Override
    public void setReadTimeout(@Nullable Duration timeout) {
        long millis = timeout == null || timeout.isZero() || timeout.isNegative() ? 0 : timeout.toMillis();
        try {
            readTimeoutMillis = millis;
            channel.configureBlocking(millis == 0);
        } catch (IOException e) {
            throw new PgConnectionException("failed to set unix socket read timeout", e);
        }
    }

    @Override
    public boolean isOpen() {
        return channel.isOpen();
    }

    @Override
    public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
            // best effort
        }
    }
}
