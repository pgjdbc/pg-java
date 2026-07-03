/**
 * The batch array-rewrite SPI (ADR-0014): a pluggable, versioned transform that turns a batched
 * parameterized statement into a single statement whose parameters are PostgreSQL arrays, so N
 * batched executions collapse into one round-trip and one server-side execution.
 *
 * <p>{@link com.jackdb.pgjava.jdbc.batch.BatchArrayRewriter} is the transform contract;
 * {@link com.jackdb.pgjava.jdbc.batch.RewriteResult} is its output (rewritten SQL, the array
 * parameter source mapping, and the update-count semantics);
 * {@link com.jackdb.pgjava.jdbc.batch.BatchRewriteSetting} parses the {@code rewriteBatchUsingArrays}
 * connection property that selects a rewriter. This package defines only the boundary; the built-in
 * rewriters and the {@code executeBatch} wiring live elsewhere.
 */
package com.jackdb.pgjava.jdbc.batch;
