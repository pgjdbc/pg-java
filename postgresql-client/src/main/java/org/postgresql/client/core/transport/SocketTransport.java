package org.postgresql.client.core.transport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocketFactory;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.HostAndPort;
import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.PgTimeoutException;

/**
 * A blocking {@link Transport} over a TCP {@link Socket}.
 *
 * <p>Connect honors a connect timeout; reads honor a socket (SO_TIMEOUT) read timeout,
 * translating {@link SocketTimeoutException} into {@link PgTimeoutException} and other
 * {@link IOException}s into {@link PgConnectionException}. Writes are guarded by a
 * {@link ReentrantLock} (never {@code synchronized}), so a virtual thread is not pinned
 * across I/O (ADR-0001). {@link #close()} closes the socket directly, which unblocks any
 * read in progress on another thread; query cancellation, by contrast, is out-of-band on
 * a separate side connection and does not close this transport (ADR-0004).
 */
@Experimental
public final class SocketTransport implements Transport {

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile boolean closed;

    private SocketTransport(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        // The driver batches frontend messages into its own reusable buffer and drains a whole batch per
        // flush, so wrapping in a BufferedOutputStream only adds a copy and a synchronized (pinning)
        // write/flush; write straight to the raw socket stream under the write lock instead.
        this.out = socket.getOutputStream();
    }

    /** Connects to {@code hostAndPort}, applying timeouts and TCP options. */
    public static SocketTransport connect(
            HostAndPort hostAndPort,
            @Nullable Duration connectTimeout,
            @Nullable Duration socketTimeout,
            boolean tcpNoDelay,
            boolean keepAlive) {
        return connect(hostAndPort, connectTimeout, socketTimeout, tcpNoDelay, keepAlive, null);
    }

    /**
     * Connects to {@code hostAndPort}, creating the socket through {@code socketFactory} when one
     * is supplied ({@code null} means a plain {@link Socket}). A factory may hand back an
     * already-connected socket (pgjdbc semantics), in which case the connect step is skipped.
     */
    public static SocketTransport connect(
            HostAndPort hostAndPort,
            @Nullable Duration connectTimeout,
            @Nullable Duration socketTimeout,
            boolean tcpNoDelay,
            boolean keepAlive,
            javax.net.@Nullable SocketFactory socketFactory) {
        Socket socket;
        try {
            socket = socketFactory != null ? socketFactory.createSocket() : new Socket();
        } catch (IOException e) {
            throw new PgConnectionException("socket factory failed to create a socket", e);
        }
        try {
            socket.setTcpNoDelay(tcpNoDelay);
            socket.setKeepAlive(keepAlive);
            if (socketTimeout != null && !socketTimeout.isZero()) {
                socket.setSoTimeout(toMillis(socketTimeout));
            }
            if (!socket.isConnected()) {
                int connectMillis = connectTimeout == null ? 0 : toMillis(connectTimeout);
                socket.connect(new InetSocketAddress(hostAndPort.host(), hostAndPort.port()), connectMillis);
            }
            return new SocketTransport(socket);
        } catch (SocketTimeoutException e) {
            closeQuietly(socket);
            throw new PgTimeoutException("connection to " + hostAndPort + " timed out", e);
        } catch (IOException e) {
            closeQuietly(socket);
            throw new PgConnectionException("failed to connect to " + hostAndPort, e);
        }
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
            closeOnFailure();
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
            closeOnFailure();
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
            closeOnFailure();
            throw new PgConnectionException("socket write failed", e);
        } finally {
            writeLock.unlock();
        }
    }

    private void closeOnFailure() {
        closed = true;
        closeQuietly(socket);
    }

    /**
     * Layers TLS over this connected socket and returns the encrypted transport, after the
     * {@code SSLRequest} exchange has agreed to TLS (ADR-0009). The plaintext output buffer
     * has already been flushed by the {@code SSLRequest} write, so the {@code SSLSocket}
     * starts from a clean stream.
     */
    public TlsTransport upgradeToTls(SSLSocketFactory factory, SSLParameters parameters, String host, int port) {
        return TlsTransport.upgrade(socket, factory, parameters, host, port);
    }

    @Override
    public boolean isOpen() {
        return !closed && !socket.isClosed();
    }

    @Override
    public void close() {
        closed = true;
        closeQuietly(socket);
    }

    @Override
    public void setReadTimeout(@Nullable Duration timeout) {
        try {
            socket.setSoTimeout(timeout == null ? 0 : toMillis(timeout));
        } catch (IOException e) {
            throw new PgConnectionException("failed to set socket read timeout", e);
        }
    }

    private static int toMillis(Duration duration) {
        return (int) Math.min(duration.toMillis(), Integer.MAX_VALUE);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // best effort
        }
    }
}
