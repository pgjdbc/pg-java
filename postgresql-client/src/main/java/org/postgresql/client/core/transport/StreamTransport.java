package org.postgresql.client.core.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;
import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.PgTimeoutException;

/**
 * The socket-independent half of a {@link Transport}: reading, writing, and the failure handling
 * both the plaintext and the TLS transport do identically. Only what depends on the socket type --
 * connecting or upgrading, closing it, setting its timeout, reporting whether it is open -- is left
 * to the subclass.
 *
 * <p>The write lock is a {@link ReentrantLock} and never a {@code synchronized} block: the driver
 * runs its blocking I/O on virtual threads, and a monitor held across a blocking write pins the
 * carrier (ADR-0001). Having the discipline in one place is the point of this class -- a second copy
 * is a second thing to get right, and reads are deliberately unlocked because a connection has one
 * reader at a time.
 */
abstract class StreamTransport implements Transport {

    private final InputStream in;
    private final OutputStream out;
    private final ReentrantLock writeLock = new ReentrantLock();

    /** Set once the transport is unusable, by {@link #close()} or by a failed write. */
    volatile boolean closed;

    StreamTransport(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
        try {
            return in.read(buffer, offset, length);
        } catch (SocketTimeoutException e) {
            throw new PgTimeoutException("socket read timed out", e);
        } catch (IOException e) {
            throw new PgConnectionException("socket read failed", e);
        }
    }

    @Override
    public void write(byte[] data, int offset, int length) {
        writeLock.lock();
        try {
            out.write(data, offset, length);
        } catch (IOException e) {
            // A failed write breaks the connection: close the socket so isOpen() reports it and the
            // owning CoreConnection registers as broken (not silently reusable by a pool).
            close();
            throw new PgConnectionException("socket write failed", e);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public void flush() {
        writeLock.lock();
        try {
            out.flush();
        } catch (IOException e) {
            close();
            throw new PgConnectionException("socket flush failed", e);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public void writeAndFlush(byte[] data, int offset, int length) {
        writeLock.lock();
        try {
            out.write(data, offset, length);
            out.flush();
        } catch (IOException e) {
            close();
            throw new PgConnectionException("socket write failed", e);
        } finally {
            writeLock.unlock();
        }
    }

    /** A timeout as the milliseconds {@code Socket.setSoTimeout} takes, saturating rather than wrapping. */
    static int toMillis(Duration duration) {
        return (int) Math.min(duration.toMillis(), Integer.MAX_VALUE);
    }
}
