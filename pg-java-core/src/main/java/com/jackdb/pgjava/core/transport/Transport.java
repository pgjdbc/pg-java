package com.jackdb.pgjava.core.transport;

/**
 * The byte-level, blocking I/O abstraction the connection orchestration drives
 * (ADR-0001). Implementations wrap a socket (TCP or Unix-domain) or an in-memory script
 * for tests. The codecs in {@code pg-java-protocol} are sans-I/O; this is where bytes
 * actually move.
 *
 * <p>Methods throw the unchecked {@code PgException} hierarchy on failure (a socket
 * implementation translates {@code IOException} into a connection exception), so the
 * orchestration stays free of checked exceptions.
 *
 * <p>A transport is used by a single thread at a time; on Java 21+ that thread may be
 * virtual, and implementations must not pin it (no {@code synchronized} across I/O).
 */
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
     * Sets the read (SO_TIMEOUT) timeout for subsequent reads; {@code null} or zero means no
     * timeout. Applied at runtime (for JDBC {@code Connection.setNetworkTimeout}); the default is a
     * no-op for in-memory transports that have no socket.
     */
    default void setReadTimeout(java.time.Duration timeout) {}

    boolean isOpen();

    @Override
    void close();
}
