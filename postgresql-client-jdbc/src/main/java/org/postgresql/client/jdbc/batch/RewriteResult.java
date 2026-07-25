package org.postgresql.client.jdbc.batch;

import java.util.Arrays;

/**
 * The output of a successful {@link BatchArrayRewriter#rewrite}: a single array-parameterized
 * statement equivalent to running the original statement once per batch row (ADR-0014).
 *
 * <p>The driver holds the batch as N rows of M scalar parameters. {@link #arrayParameterSources()}
 * says how to transpose them into the rewritten statement's array parameters: array parameter
 * {@code j} (0-based, in the rewritten statement's parameter order) is built from the original
 * per-row parameter at index {@code arrayParameterSources()[j]}, taking that parameter's value from
 * every batch row in order. The rewritten SQL therefore has exactly
 * {@code arrayParameterSources().length} parameters, all arrays.
 *
 * <p>Invariant (enforced by contract, ADR-0014): a rewrite never moves a parameter value into SQL
 * text. Every original value reaches the server as an array element, never inlined.
 *
 * @param sql the rewritten statement whose parameters are all arrays
 * @param arrayParameterSources for each array parameter, the 0-based original per-row parameter
 *     index whose values form that array's elements; defensively copied
 * @param countSemantics how the driver reconstructs JDBC per-element update counts
 */
public record RewriteResult(String sql, int[] arrayParameterSources, CountSemantics countSemantics) {

    public RewriteResult {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("sql must be non-blank");
        }
        if (arrayParameterSources == null) {
            throw new IllegalArgumentException("arrayParameterSources must not be null");
        }
        if (countSemantics == null) {
            throw new IllegalArgumentException("countSemantics must not be null");
        }
        arrayParameterSources = arrayParameterSources.clone();
        for (int source : arrayParameterSources) {
            if (source < 0) {
                throw new IllegalArgumentException(
                        "arrayParameterSources entries must be >= 0: " + Arrays.toString(arrayParameterSources));
            }
        }
    }

    /**
     * For each array parameter of {@link #sql()}, the 0-based original per-row parameter index that
     * feeds it. Returns a copy; callers may not mutate the result.
     */
    @Override
    public int[] arrayParameterSources() {
        return arrayParameterSources.clone();
    }

    /** The number of array parameters in the rewritten statement. */
    public int arrayParameterCount() {
        return arrayParameterSources.length;
    }
}
