package org.postgresql.client.core;

/**
 * The handle for one statement queued on a {@link PgPipeline} (ADR-0019). Handles resolve strictly
 * in queue order: {@link #results()} first auto-completes every earlier unread handle (draining and
 * discarding their rows, the {@link PgResultStream#close()} philosophy), flushes this statement to
 * the server if it has not been written yet, and then serves its result.
 *
 * <p>Single-threaded, like the connection that produced it (ADR-0005). Obtained from
 * {@link PgPipeline#queue(String)}; the driver supplies the only implementation.
 */
public interface PgPipelineStatement {

    /**
     * This statement's result, blocking until it is available; one-shot. Throws the statement's
     * mapped server error if it failed, or a {@link PgException} whose cause is the section's first
     * error if the statement was skipped (the server discards everything after a failure until the
     * section's Sync, ADR-0019). Rows the pipeline read ahead while later statements were being
     * flushed are served from the handle's buffer first, then live off the wire.
     */
    PgResultStream results();
}
