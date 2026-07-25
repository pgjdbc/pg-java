package org.postgresql.client.jdbc.batch;

import java.util.Optional;

/**
 * A pluggable transform that rewrites a JDBC batch of one parameterized {@code INSERT ... VALUES}
 * statement into a single multi-row {@code VALUES} statement, the faithful analogue of pgjdbc's
 * {@code reWriteBatchedInserts} (ADR-0016). N batched executions collapse into one statement per chunk:
 *
 * <pre>{@code
 * INSERT INTO t (a, b) VALUES (?, ?)             (batched N times)
 *   ->  INSERT INTO t (a, b) VALUES (?, ?), (?, ?), ... (N tuples, N*2 parameters)
 * }</pre>
 *
 * <p>Given the user's SQL and the per-row parameter count, {@link #rewrite} returns a
 * {@link ValuesTemplate} -- the fixed statement prefix plus a single-row tuple description the executor
 * stamps out once per batch row -- or empty to decline (the driver then runs the batch
 * statement-by-statement). A rewriter must be pure and deterministic and must decline rather than guess
 * on any form it does not fully recognize.
 *
 * <p>Unlike the array rewriter (ADR-0014), the output SQL grows with the batch size and consumes N*M
 * scalar parameters, so the executor must chunk the batch to stay under the protocol's bind-parameter
 * cap. That chunking, and the power-of-two chunk sizing that bounds prepared-statement churn, live in
 * the executor; a rewriter only describes the single-row template.
 *
 * <p><b>Invariant.</b> A rewriter must never move a parameter <i>value</i> into SQL text. Every tuple
 * slot must map, via {@link ValuesTemplate#tupleParameterSources()}, to a bound {@code ?} fed by an
 * original per-row parameter, so values reach the server bound, never inlined.
 *
 * <p>Rewriters are versioned. A rewriter's grammar may grow only in a new {@link #id() id}; an accepted
 * id's behavior is fixed, so pinning a version keeps batch semantics stable across driver upgrades.
 * Implementations may be selected by the {@code rewriteBatchUsingMultipleValues} connection property;
 * see {@link BatchRewriteSetting}.
 */
public interface BatchValuesRewriter {

    /**
     * A stable identifier for this rewriter and its grammar version, for logging and for pinning via
     * the connection property (for example {@code "builtin/insert-values@1"}). The behavior of a given
     * id must not change once released.
     */
    String id();

    /**
     * Attempts to rewrite {@code sql} -- a single statement carrying {@code parameterCount} '?'
     * placeholders per batch row -- into a multi-row {@code VALUES} template, or returns empty to
     * decline and let the batch run normally.
     *
     * @param sql the original batched statement, after any JDBC-escape processing
     * @param parameterCount the number of bind parameters in one batch row
     * @return the template, or empty to decline
     */
    Optional<ValuesTemplate> rewrite(String sql, int parameterCount);
}
