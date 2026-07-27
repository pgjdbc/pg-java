package org.postgresql.client.core;

/**
 * The handle for a bulk-bind unit queued on a {@link PgPipeline} (ADR-0019): one statement bound
 * over N parameter sets, resolving to one update count per set -- the batch shape, expressible on
 * the pipeline without a handle per row. The sets stream as window-sized chunks, so a bulk unit
 * costs no per-set allocation.
 *
 * <p>Unlike {@code executeBatch} on the connection, whose windows each commit as their own implicit
 * transaction, a bulk unit's commit boundaries are wherever the caller placed
 * {@link PgPipeline#sync()}: the prefix counts carried by a failure are <em>completed</em> sets,
 * and whether they are committed depends on that Sync placement.
 *
 * <p>Single-threaded, like the connection that produced it (ADR-0005). Obtained from
 * {@link PgPipeline#queueBatch(String, java.util.List)}; the driver supplies the only implementation.
 */
public interface PgPipelineBatch {

    /**
     * One update count per parameter set, blocking until every set resolves; one-shot. On a
     * failure -- the server erroring a set, an earlier statement failing the section, or a
     * row-returning set (bulk entries must be row-count statements, mirroring
     * {@code executeBatch}) -- throws a {@link PgBatchException} carrying the counts of the sets
     * that completed before it.
     */
    long[] counts();
}
