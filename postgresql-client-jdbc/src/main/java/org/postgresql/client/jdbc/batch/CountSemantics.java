package org.postgresql.client.jdbc.batch;

/**
 * How a {@link RewriteResult} lets the driver reconstruct JDBC per-element update counts from the
 * single execution of a rewritten batch (ADR-0014). The array-rewrite runs the whole batch as one
 * statement, so the individual per-element counts are not always recoverable.
 */
public enum CountSemantics {

    /**
     * Every batch element affects exactly one row (a plain {@code INSERT ... VALUES}), so the driver
     * reports an update count of {@code 1} for each element. Exact and spec-correct.
     */
    ONE_PER_ELEMENT,

    /**
     * Only the aggregate affected-row total is knowable from the single execution (an
     * {@code UPDATE}/{@code DELETE} rewritten via an array join or {@code = ANY(...)}); the
     * per-element split cannot be reconstructed. The JDBC layer reports a no-information count for
     * each element. Callers that depend on per-element counts -- optimistic-locking
     * {@code rowCount == 1} checks, and ORMs built on them -- must not enable a rewriter that uses
     * this.
     */
    AGGREGATE_ONLY
}
