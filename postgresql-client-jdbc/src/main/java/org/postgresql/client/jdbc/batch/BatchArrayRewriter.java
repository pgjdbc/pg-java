package org.postgresql.client.jdbc.batch;

import java.util.Optional;

/**
 * A pluggable transform that rewrites a JDBC batch of one parameterized statement into a single
 * statement whose parameters are PostgreSQL arrays, so N batched executions collapse into one
 * round-trip and one server-side execution (ADR-0014).
 *
 * <p>Given the user's SQL and the per-row parameter count, {@link #rewrite} either returns a
 * {@link RewriteResult} describing an equivalent array-parameterized statement, or empty to decline
 * (the driver then runs the batch statement-by-statement). A rewriter must be pure and deterministic:
 * the same input always yields the same result, and it must decline rather than guess on any form it
 * does not fully recognize.
 *
 * <p><b>Invariant.</b> A rewriter must never move a parameter <i>value</i> into SQL text. Every
 * original per-row parameter must map, via {@link RewriteResult#arrayParameterSources()}, to an
 * element of one array parameter, so values reach the server bound, never inlined. This preserves the
 * driver's "values are never inlined" safety property regardless of which rewriter is installed.
 *
 * <p>The driver, not the rewriter, resolves parameter types: it Parses and Describes the rewritten
 * statement to learn its array parameter OIDs, then builds the arrays. A rewriter may pin element
 * types by emitting explicit {@code ::type[]} casts, but is not required to.
 *
 * <p>Rewriters are versioned. A rewriter's grammar (which statements it rewrites) may grow only in a
 * new {@link #id() id}; an accepted id's behavior is fixed, so that pinning a version keeps batch
 * semantics stable across driver upgrades. Implementations may be selected by the
 * {@code rewriteBatchUsingArrays} connection property; see {@link BatchRewriteSetting}.
 */
public interface BatchArrayRewriter {

    /**
     * A stable identifier for this rewriter and its grammar version, for logging and for pinning via
     * the connection property (for example {@code "builtin/insert@1"}). The behavior of a given id
     * must not change once released.
     */
    String id();

    /**
     * Attempts to rewrite {@code sql} -- a single statement carrying {@code parameterCount} '?'
     * placeholders per batch row -- into an array-parameterized form, or returns empty to decline and
     * let the batch run normally.
     *
     * @param sql the original batched statement, after any JDBC-escape processing
     * @param parameterCount the number of bind parameters in one batch row
     * @return the rewrite, or empty to decline
     */
    Optional<RewriteResult> rewrite(String sql, int parameterCount);
}
