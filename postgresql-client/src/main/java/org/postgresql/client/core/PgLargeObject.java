package org.postgresql.client.core;

/**
 * An open large object (Phase 19), backed by a server-side file descriptor obtained from
 * {@code lo_open}. Read, write and seek go through the legacy fastpath protocol.
 *
 * <p>The handle is valid only inside the transaction that opened it -- that is the server's rule,
 * not the driver's -- and must be {@link #close() closed}. A caller that wants a value to outlive
 * the transaction should read it out, or reopen the object by OID.
 *
 * <p>Obtained from {@link PgConnection#openLargeObject(long, int)}; the driver supplies the only
 * implementation.
 *
 * <p>The 64-bit positions need PostgreSQL 9.3 or later. On an older server the driver falls back to
 * the 32-bit fastpath where the offset fits, and fails with an explicit message where it does not,
 * rather than silently truncating past 2 GB (ADR-0004).
 */
public interface PgLargeObject extends AutoCloseable {

    /** Reads up to {@code length} bytes from the current position. */
    byte[] read(int length);

    /** Writes {@code data} at the current position and returns the number of bytes written. */
    int write(byte[] data);

    /** Seeks to {@code offset} relative to {@code whence} ({@code SEEK_SET}/{@code CUR}/{@code END}). */
    int seek(int offset, int whence);

    /** The current read/write position. */
    int tell();

    /** Seeks with a 64-bit offset, for objects larger than 2 GB. */
    long seek64(long offset, int whence);

    /** The current read/write position as a 64-bit offset. */
    long tell64();

    /** Truncates (or zero-extends) the object to {@code length} bytes. */
    void truncate(int length);

    /** Truncates (or zero-extends) the object to a 64-bit {@code length}. */
    void truncate64(long length);

    /** Closes the server-side descriptor. Closing twice is a no-op. */
    @Override
    void close();
}
