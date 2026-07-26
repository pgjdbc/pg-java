package org.postgresql.client.jdbc.batch;

import java.util.Optional;

/**
 * The v1 built-in {@link BatchValuesRewriter} (ADR-0016): rewrites a strict single-row, all-placeholder
 * {@code INSERT ... VALUES} into a multi-row {@code VALUES} template, the faithful analogue of pgjdbc's
 * {@code reWriteBatchedInserts}.
 *
 * <pre>{@code
 * INSERT INTO t (a, b, c) VALUES (?, ?, ?)
 *   ->  prefix "INSERT INTO t (a, b, c) VALUES", tuple (?, ?, ?)
 *   (the executor stamps the tuple once per batch row: VALUES (?,?,?), (?,?,?), ...)
 * }</pre>
 *
 * <p>Each batch row contributes one {@code VALUES} tuple, so a batch of N rows inserts exactly N rows;
 * counts are {@link CountSemantics#ONE_PER_ELEMENT}. The strict single-row INSERT shape is recognized
 * by {@link InsertShape}, which declines (so the batch runs normally) on anything it does not fully
 * recognize.
 */
public final class InsertMultiValuesRewriter implements BatchValuesRewriter {

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public InsertMultiValuesRewriter() {}

    /** The stable, versioned id (ADR-0016): the grammar of this id must not change once released. */
    public static final String ID = "builtin/insert-values@1";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<ValuesTemplate> rewrite(String sql, int parameterCount) {
        return InsertShape.recognize(sql, parameterCount).map(InsertMultiValuesRewriter::toValuesTemplate);
    }

    /**
     * Builds the multi-row {@code VALUES} template from a recognized INSERT: reproduces the table
     * reference and column-list text verbatim as the prefix ending in {@code VALUES}, with one tuple
     * slot per column fed by the original per-row parameter of the same index.
     */
    private static ValuesTemplate toValuesTemplate(InsertShape.Match m) {
        int columns = m.columnCount();
        String prefix = "INSERT INTO " + m.tableText() + " " + m.columnListText() + " VALUES";
        int[] sources = new int[columns];
        for (int j = 0; j < columns; j++) {
            sources[j] = j; // tuple slot j is fed by original per-row parameter j (identity: column order)
        }
        return new ValuesTemplate(prefix, sources, "", CountSemantics.ONE_PER_ELEMENT);
    }
}
