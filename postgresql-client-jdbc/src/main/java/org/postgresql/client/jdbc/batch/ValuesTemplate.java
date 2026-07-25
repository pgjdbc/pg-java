package org.postgresql.client.jdbc.batch;

import java.util.Arrays;

/**
 * The output of a successful {@link BatchValuesRewriter#rewrite}: a description of a multi-row
 * {@code VALUES} statement equivalent to running the original statement once per batch row (ADR-0016).
 *
 * <p>The executor builds the statement as {@code prefix + " " + tuple + ", " + tuple + ... + suffix},
 * one tuple per batch row. Each tuple is {@code (?, ?, ...)} with {@code tupleParameterSources.length}
 * placeholders; tuple slot {@code s} (0-based) binds the value of the original per-row parameter at
 * index {@code tupleParameterSources[s]}. For the strict single-row INSERT the mapping is the identity
 * ({@code [0, 1, ..., M-1]}), so a tuple is simply the row's M parameters in order.
 *
 * <p>Invariant (enforced by contract, ADR-0016): a rewrite never moves a parameter value into SQL
 * text. Every tuple slot is a bound {@code ?}; only the number of placeholders changes.
 *
 * @param prefix the fixed statement text up to and including {@code VALUES} (for example
 *     {@code "INSERT INTO t (a, b) VALUES"})
 * @param tupleParameterSources for each tuple slot, the 0-based original per-row parameter index that
 *     feeds it; defensively copied
 * @param suffix the fixed statement text after the last tuple (empty in v1; reserved for forms such as
 *     {@code ON CONFLICT}/{@code RETURNING} a later grammar may support)
 * @param countSemantics how the driver reconstructs JDBC per-element update counts
 */
public record ValuesTemplate(String prefix, int[] tupleParameterSources, String suffix, CountSemantics countSemantics) {

    public ValuesTemplate {
        if (prefix == null || prefix.isBlank()) {
            throw new IllegalArgumentException("prefix must be non-blank");
        }
        if (tupleParameterSources == null) {
            throw new IllegalArgumentException("tupleParameterSources must not be null");
        }
        if (tupleParameterSources.length == 0) {
            throw new IllegalArgumentException("tupleParameterSources must not be empty");
        }
        if (suffix == null) {
            throw new IllegalArgumentException("suffix must not be null (use \"\" for none)");
        }
        if (countSemantics == null) {
            throw new IllegalArgumentException("countSemantics must not be null");
        }
        tupleParameterSources = tupleParameterSources.clone();
        for (int source : tupleParameterSources) {
            if (source < 0) {
                throw new IllegalArgumentException(
                        "tupleParameterSources entries must be >= 0: " + Arrays.toString(tupleParameterSources));
            }
        }
    }

    /**
     * For each tuple slot, the 0-based original per-row parameter index that feeds it. Returns a copy;
     * callers may not mutate the result.
     */
    @Override
    public int[] tupleParameterSources() {
        return tupleParameterSources.clone();
    }

    /** The number of placeholders in one tuple (the per-row parameter count of the rewritten form). */
    public int tupleParameterCount() {
        return tupleParameterSources.length;
    }
}
