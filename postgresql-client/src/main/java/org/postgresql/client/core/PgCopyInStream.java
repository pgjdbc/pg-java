package org.postgresql.client.core;

/**
 * A write stream over {@code COPY ... FROM STDIN} (Phase 17): {@link #write} sends a raw CopyData
 * chunk, {@link #done()} finishes the copy and returns the row count, and {@link #fail} aborts it
 * with a server error. The connection is busy until the copy finishes or is aborted.
 *
 * <p>Obtained from {@link PgConnection#copyIn(String)}; the driver supplies the only implementation.
 * Chunks are buffered and flushed in batches rather than one write per call, so a caller streaming
 * many small chunks does not pay a syscall for each.
 */
public interface PgCopyInStream extends AutoCloseable {

    /** Buffers one chunk of COPY payload; the array is retained until the batch flushes. */
    void write(byte[] chunk);

    /**
     * Buffers {@code length} bytes of COPY payload starting at {@code offset}. The bytes are copied
     * out before this returns, so the caller may reuse {@code chunk} immediately (unlike
     * {@link #write(byte[])}, which retains the array until the batch flushes). Lets a caller
     * streaming from a reused transfer buffer hand a slice directly, without copying it first.
     */
    void write(byte[] chunk, int offset, int length);

    /** Finishes the copy (CopyDone) and returns the number of rows the server reported. */
    long done();

    /** Aborts the copy (CopyFail); the server raises an error carrying {@code message}. */
    void fail(String message);

    /**
     * Aborts an unfinished copy and releases the connection. Never throws: the abort raises a server
     * error by design, and a caller closing a copy it is abandoning should not have to handle it.
     * A copy already finished by {@link #done()} or {@link #fail} closes as a no-op.
     */
    @Override
    void close();
}
