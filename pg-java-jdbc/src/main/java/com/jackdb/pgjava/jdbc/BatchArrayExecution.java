package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.TypedNull;
import com.jackdb.pgjava.jdbc.batch.BatchArrayRewriter;
import com.jackdb.pgjava.jdbc.batch.CountSemantics;
import com.jackdb.pgjava.jdbc.batch.RewriteResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Internal planning for the batch array-rewrite (ADR-0014): decide whether a batch can be rewritten
 * and, if so, transpose the batched rows into the array parameters. Pure and side-effect free so the
 * decision logic is unit-testable without a connection; {@code PgPreparedStatement} executes the plan.
 */
final class BatchArrayExecution {

    private BatchArrayExecution() {}

    /**
     * A ready-to-run array batch: the rewritten SQL (still with {@code ?} placeholders, to run through
     * the normal parser), the per-column array parameters transposed from the batch (each element is a
     * {@code List} that binds as one PostgreSQL array), and the update-count semantics.
     */
    record Plan(String rewrittenSql, List<Object> arrayParameters, CountSemantics countSemantics) {}

    /**
     * Plans an array rewrite for {@code batch}, or empty to fall back to the per-element loop. Declines
     * when the rewriter declines, the batch is empty, a rewrite parameter source is out of range, or any
     * target column is entirely null across the batch -- an all-null column carries no element type, so
     * the bound array would be untyped and {@code unnest(...)} could not resolve it.
     */
    static Optional<Plan> plan(
            BatchArrayRewriter rewriter, String placeholderSql, int parameterCount, List<Object[]> batch) {
        if (batch.isEmpty()) {
            return Optional.empty();
        }
        Optional<RewriteResult> rewrite = rewriter.rewrite(placeholderSql, parameterCount);
        if (rewrite.isEmpty()) {
            return Optional.empty();
        }
        RewriteResult result = rewrite.get();
        int[] sources = result.arrayParameterSources();
        List<Object> arrays = new ArrayList<>(sources.length);
        for (int source : sources) {
            if (source >= parameterCount) {
                return Optional.empty(); // a misbehaving rewriter mapped past the row's parameters
            }
            List<Object> column = new ArrayList<>(batch.size());
            boolean anyNonNull = false;
            for (Object[] row : batch) {
                // setNull(...) stores a TypedNull sentinel; in an array it is just a null element, and
                // the array's element type comes from the non-null values (or, if none, we decline).
                Object value = row[source] instanceof TypedNull ? null : row[source];
                column.add(value);
                anyNonNull |= value != null;
            }
            if (!anyNonNull) {
                return Optional.empty();
            }
            arrays.add(column);
        }
        return Optional.of(new Plan(result.sql(), arrays, result.countSemantics()));
    }
}
