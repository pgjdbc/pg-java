package org.postgresql.client.jdbc.batch;

import java.util.Optional;

/**
 * The v1 built-in {@link BatchArrayRewriter} (ADR-0014): rewrites a strict single-row,
 * all-placeholder {@code INSERT ... VALUES} into one array-parameterized statement.
 *
 * <pre>{@code
 * INSERT INTO t (a, b, c) VALUES (?, ?, ?)
 *   ->  INSERT INTO t (a, b, c) SELECT * FROM unnest(?, ?, ?)
 * }</pre>
 *
 * <p>Each column's {@code ?} becomes one array parameter (in column order), so a batch of N rows is
 * bound as M arrays of length N and executed once. Counts are {@link CountSemantics#ONE_PER_ELEMENT}
 * (every {@code VALUES} row inserts exactly one row).
 *
 * <p>The strict single-row INSERT shape is recognized by {@link InsertShape}, which declines (so the
 * batch runs normally) on anything it does not fully recognize. This is a pure SQL-shape transform and
 * is type-blind: type-based exclusions (a column whose type has no array form, or an array-typed column
 * that would need a two-dimensional array) are enforced by the executor when it resolves parameter
 * types, not here.
 */
public final class InsertArrayRewriter implements BatchArrayRewriter {

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public InsertArrayRewriter() {}

    /** The stable, versioned id (ADR-0014): the grammar of this id must not change once released. */
    public static final String ID = "builtin/insert@1";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<RewriteResult> rewrite(String sql, int parameterCount) {
        return InsertShape.recognize(sql, parameterCount).map(InsertArrayRewriter::toArrayRewrite);
    }

    /**
     * Builds the array-parameterized rewrite from a recognized INSERT: reproduces the table reference
     * and column-list text verbatim and appends {@code SELECT * FROM unnest(?, ...)}, one array
     * parameter per column (fed by the original per-row parameter of the same index).
     */
    private static RewriteResult toArrayRewrite(InsertShape.Match m) {
        int columns = m.columnCount();
        String rewritten = "INSERT INTO " + m.tableText() + " " + m.columnListText() + " SELECT * FROM unnest("
                + placeholderList(columns) + ")";
        int[] sources = new int[columns];
        for (int j = 0; j < columns; j++) {
            sources[j] = j; // array j is fed by original per-row parameter j (identity: column order)
        }
        return new RewriteResult(rewritten, sources, CountSemantics.ONE_PER_ELEMENT);
    }

    private static String placeholderList(int count) {
        StringBuilder b = new StringBuilder(count * 3);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                b.append(", ");
            }
            b.append('?');
        }
        return b.toString();
    }
}
