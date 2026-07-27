package org.postgresql.client.core;

import org.jspecify.annotations.Nullable;

/**
 * A pull stream over {@code COPY ... TO STDOUT} (Phase 17): {@link #readChunk()} returns the next
 * raw CopyData chunk, or {@code null} at the end of the copy. Each chunk is bounded by the
 * connection's pre-read message-size limit (ADR-0008), so an oversized chunk fails fast rather
 * than over-allocating. {@link #close()} drains any remaining data and releases the connection.
 *
 * <p>Obtained from {@link PgConnection#copyOut(String)}; the driver supplies the only
 * implementation. The connection stays busy until the stream is drained or closed, so a
 * try-with-resources is the shape to reach for.
 */
public interface PgCopyOutStream extends AutoCloseable {

    /** The next chunk of COPY data, or {@code null} once the copy is complete. */
    byte @Nullable [] readChunk();

    /**
     * The number of rows the server reported for the copy (from the {@code COPY n} tag), available
     * once the stream has been fully drained; {@code 0} before completion.
     */
    long handledRowCount();

    /**
     * Discards whatever is left of the copy and releases the connection. Never throws: a caller
     * closing a copy it no longer wants should not have to handle the failure of a read it did not
     * ask for.
     */
    @Override
    void close();
}
