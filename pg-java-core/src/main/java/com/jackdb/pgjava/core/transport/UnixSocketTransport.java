package com.jackdb.pgjava.core.transport;

import com.jackdb.pgjava.core.PgConnectionException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A blocking {@link Transport} over a Unix-domain socket ({@link SocketChannel} with an
 * {@link UnixDomainSocketAddress}, Java 16+).
 *
 * <p>A connection host that is empty or an absolute path denotes a local socket; the
 * PostgreSQL socket file in a directory is {@code <dir>/.s.PGSQL.<port>}
 * ({@link #postgresSocketPath}). Blocking channel I/O is virtual-thread friendly and
 * does not pin (ADR-0001); writes are guarded by a {@link ReentrantLock}.
 *
 * <p>Read timeouts are not applied to Unix sockets (local, low-latency); the socket
 * timeout setting is honored by the TCP transport.
 */
public final class UnixSocketTransport implements Transport {

    private final SocketChannel channel;
    private final ReentrantLock writeLock = new ReentrantLock();

    private UnixSocketTransport(SocketChannel channel) {
        this.channel = channel;
    }

    /** Connects to the Unix-domain socket at {@code socketPath}. */
    public static UnixSocketTransport connect(Path socketPath) {
        try {
            SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX);
            channel.connect(UnixDomainSocketAddress.of(socketPath));
            return new UnixSocketTransport(channel);
        } catch (IOException e) {
            throw new PgConnectionException("failed to connect to unix socket " + socketPath, e);
        }
    }

    /** The PostgreSQL Unix socket file path for a directory and port: {@code dir/.s.PGSQL.port}. */
    public static Path postgresSocketPath(String directory, int port) {
        return Path.of(directory, ".s.PGSQL." + port);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
        try {
            return channel.read(ByteBuffer.wrap(buffer, offset, length));
        } catch (IOException e) {
            throw new PgConnectionException("unix socket read failed", e);
        }
    }

    @Override
    public void write(byte[] data, int offset, int length) {
        writeLock.lock();
        try {
            ByteBuffer buffer = ByteBuffer.wrap(data, offset, length);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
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
