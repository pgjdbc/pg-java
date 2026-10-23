package org.postgresql.client.core;

/**
 * The driver's {@link PgLargeObject}: a server-side descriptor from {@code lo_open}, driven through
 * the legacy fastpath calls, with the pre-9.3 fallbacks for the 64-bit positions.
 */
final class CoreLargeObject implements PgLargeObject {

    private final CoreConnection connection;
    private final int fd;
    private boolean closed;

    CoreLargeObject(CoreConnection connection, int fd) {
        this.connection = connection;
        this.fd = fd;
    }

    @Override
    public byte[] read(int length) {
        requireOpen();
        byte[] result = connection.fastpathCall(
                LargeObjects.LO_READ, new byte[][] {LargeObjects.int4(fd), LargeObjects.int4(length)});
        if (result == null) {
            return new byte[0];
        }
        // Callers size their destination by what they asked for; a longer reply would overrun it.
        if (result.length > length) {
            throw new PgException(
                    "lo_read returned " + result.length + " bytes, more than the " + length + " requested");
        }
        return result;
    }

    @Override
    public int write(byte[] data) {
        requireOpen();
        return LargeObjects.toInt4(LargeObjects.required(
                connection.fastpathCall(LargeObjects.LO_WRITE, new byte[][] {LargeObjects.int4(fd), data}),
                "lo_write"));
    }

    @Override
    public int seek(int offset, int whence) {
        requireOpen();
        return LargeObjects.toInt4(LargeObjects.required(
                connection.fastpathCall(
                        LargeObjects.LO_LSEEK,
                        new byte[][] {LargeObjects.int4(fd), LargeObjects.int4(offset), LargeObjects.int4(whence)}),
                "lo_lseek"));
    }

    @Override
    public int tell() {
        requireOpen();
        return LargeObjects.toInt4(LargeObjects.required(
                connection.fastpathCall(LargeObjects.LO_TELL, new byte[][] {LargeObjects.int4(fd)}), "lo_tell"));
    }

    @Override
    public long seek64(long offset, int whence) {
        requireOpen();
        if (!supports64()) {
            return seekLegacy(offset, whence);
        }
        return LargeObjects.toInt8(LargeObjects.required(
                connection.fastpathCall(
                        LargeObjects.LO_LSEEK64,
                        new byte[][] {LargeObjects.int4(fd), LargeObjects.int8(offset), LargeObjects.int4(whence)}),
                "lo_lseek64"));
    }

    @Override
    public long tell64() {
        requireOpen();
        if (!supports64()) {
            return tell();
        }
        return LargeObjects.toInt8(LargeObjects.required(
                connection.fastpathCall(LargeObjects.LO_TELL64, new byte[][] {LargeObjects.int4(fd)}), "lo_tell64"));
    }

    @Override
    public void truncate(int length) {
        requireOpen();
        connection.fastpathCall(
                LargeObjects.LO_TRUNCATE, new byte[][] {LargeObjects.int4(fd), LargeObjects.int4(length)});
    }

    @Override
    public void truncate64(long length) {
        requireOpen();
        if (!supports64()) {
            truncate(requireInt(length, "lo_truncate64"));
            return;
        }
        connection.fastpathCall(
                LargeObjects.LO_TRUNCATE64, new byte[][] {LargeObjects.int4(fd), LargeObjects.int8(length)});
    }

    /** Whether the server has the 64-bit fastpath functions (PG9.3+, ADR-0004). */
    private boolean supports64() {
        return connection.capabilities().supportsLargeObject64();
    }

    /** The pre-9.3 {@code lo_lseek} fallback: in-range offsets only, widened to a long. */
    private long seekLegacy(long offset, int whence) {
        return seek(requireInt(offset, "lo_lseek64"), whence);
    }

    private int requireInt(long value, String function) {
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new PgException(function + " requires PostgreSQL 9.3 or later; this server ("
                    + connection.capabilities().serverVersion().major() + "."
                    + connection.capabilities().serverVersion().minor()
                    + ") cannot address large-object offsets past 2 GB");
        }
        return (int) value;
    }

    private void requireOpen() {
        if (closed) {
            throw new PgException("large object is closed");
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        connection.fastpathCall(LargeObjects.LO_CLOSE, new byte[][] {LargeObjects.int4(fd)});
    }
}
