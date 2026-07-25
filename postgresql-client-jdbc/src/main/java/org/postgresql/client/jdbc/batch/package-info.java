/**
 * The batch-rewrite SPIs: pluggable, versioned transforms that collapse a batched parameterized
 * statement into fewer round-trips. Two coexist, each opt-in via its own connection property and each
 * recognizing the strict single-row INSERT via {@link org.postgresql.client.jdbc.batch.InsertShape}:
 *
 * <ul>
 *   <li><b>Array rewrite (ADR-0014)</b> -- {@link org.postgresql.client.jdbc.batch.BatchArrayRewriter}
 *       turns the batch into one statement whose parameters are PostgreSQL arrays
 *       ({@code SELECT * FROM unnest(...)}), output as {@link org.postgresql.client.jdbc.batch.RewriteResult}.
 *       Constant SQL, M array parameters, cap-free -- pg-java's preferred path. Selected by
 *       {@code rewriteBatchUsingArrays}.
 *   <li><b>Multi-values rewrite (ADR-0016)</b> -- {@link org.postgresql.client.jdbc.batch.BatchValuesRewriter}
 *       turns the batch into one multi-row {@code VALUES} statement per chunk, output as
 *       {@link org.postgresql.client.jdbc.batch.ValuesTemplate}. The faithful analogue of pgjdbc's
 *       {@code reWriteBatchedInserts}. Selected by {@code rewriteBatchUsingMultipleValues}.
 * </ul>
 *
 * <p>{@link org.postgresql.client.jdbc.batch.BatchRewriteSetting} parses either connection property into a
 * selection. This package defines only the boundaries; the built-in rewriters live here while the
 * {@code executeBatch} wiring lives in the enclosing package.
 */
package org.postgresql.client.jdbc.batch;
