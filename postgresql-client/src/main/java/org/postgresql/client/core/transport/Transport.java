package org.postgresql.client.core.transport;

import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Experimental;

/**
 * The byte-level, blocking I/O abstraction the connection orchestration drives
 * (ADR-0001). Implementations wrap a socket (TCP or Unix-domain) or an in-memory script
 * for tests. The codecs in {@code postgresql-client-protocol} are sans-I/O; this is where bytes
 * actually move.
 *
 * <p>Methods throw the unchecked {@code PgException} hierarchy on failure (a socket
 * implementation translates {@code IOException} into a connection exception), so the
 * orchestration stays free of checked exceptions.
 *
 * <p>A transport is used by a single thread at a time; on Java 21+ that thread may be
 * virtual, and implementations must not pin it (no {@code synchronized} across I/O).
 */
@Experimental
public interface Transport extends AutoCloseable {

    /**
     * Reads up to {@code length} bytes into {@code buffer} at {@code offset}, blocking
     * until at least one byte is available; returns the count read, or -1 at end of stream.
     */
    int read(byte[] buffer, int offset, int length);

    default int read(byte[] buffer) {
        return read(buffer, 0, buffer.length);
    }

    /** Writes {@code length} bytes from {@code data} at {@code offset} (may buffer). */
    void write(byte[] data, int offset, int length);

    default void write(byte[] data) {
        write(data, 0, data.length);
    }

    /** Flushes any buffered output to the peer. */
    void flush();

    /**
     * Writes {@code length} bytes from {@code data} at {@code offset} and makes them visible to the peer
     * in one step. The driver drains a complete encoded batch per flush, so the socket transports
     * override this to take their write lock once (rather than once for {@link #write} and again for
     * {@link #flush}) and write straight to the raw socket stream -- no intermediate buffering, and no
     * {@code synchronized} JDK stream method that would pin a virtual thread. The default composes the
     * two operations for in-memory/mock transports.
     */
    default void writeAndFlush(byte[] data, int offset, int length) {
        write(data, offset, length);
        flush();
    }

    default void writeAndFlush(byte[] data) {
        writeAndFlush(data, 0, data.length);
    }

    /**
     * Sets the read (SO_TIMEOUT) timeout for subsequent reads; {@code null} or zero means no
     * timeout. Applied at runtime (for JDBC {@code Connection.setNetworkTimeout}); the default is a
     * no-op for in-memory transports that have no socket.
     */
    default void setReadTimeout(java.time.@Nullable Duration timeout) {}

    boolean isOpen();

    @Override
    void close();
}
