package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.jdbc.batch.CountSemantics;
import com.jackdb.pgjava.jdbc.batch.ValuesTemplate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Internal planning for the multi-row {@code VALUES} batch rewrite (ADR-0016): decide whether a batch
 * can be rewritten and, if so, expand it into one or more multi-row {@code VALUES} statements, chunked
 * to stay under the protocol's bind-parameter cap. Pure and side-effect free so the decision logic is
 * unit-testable without a connection; {@code PgPreparedStatement} executes the plan.
 */
final class BatchMultiValuesExecution {

    private BatchMultiValuesExecution() {}

    /** Maximum parameter values in one protocol Bind: the count field is an unsigned 16-bit integer. */
    static final int MAX_BIND_PARAMETERS = 65535;

    /**
     * One multi-row {@code VALUES} statement covering a run of consecutive batch rows: its flattened
     * row-major parameters and how many batch rows it inserts. The statement text is not stored here --
     * it depends only on the (cached) template and {@code rowCount}, so the executor resolves it through
     * {@link #chunkSql} and caches it per row count rather than rebuilding it per flush (N5.7).
     */
    record Chunk(List<Object> parameters, int rowCount) {}

    /** A ready-to-run multi-values batch: the per-chunk statements and the update-count semantics. */
    record Plan(List<Chunk> chunks, int totalElements, CountSemantics countSemantics) {}

    /**
     * Plans a multi-values rewrite for {@code batch} from an already-resolved {@code template} (cached
     * per prepared statement, task 10), or empty to fall back to the per-element loop. Declines when the
     * batch is empty, a tuple slot maps out of range, or one row alone would exceed the bind-parameter cap.
     */
    static Optional<Plan> plan(ValuesTemplate template, int parameterCount, List<Object[]> batch) {
        if (batch.isEmpty()) {
            return Optional.empty();
        }
        int[] sources = template.tupleParameterSources();
        for (int source : sources) {
            if (source >= parameterCount) {
                return Optional.empty(); // a misbehaving rewriter mapped past the row's parameters
            }
        }
        int maxRowsPerChunk = MAX_BIND_PARAMETERS / sources.length;
        if (maxRowsPerChunk == 0) {
            return Optional.empty(); // a single row already exceeds the parameter cap
        }
        List<Chunk> chunks = new ArrayList<>();
        int offset = 0;
        for (int size : chunkSizes(batch.size(), maxRowsPerChunk)) {
            chunks.add(buildChunk(sources, batch, offset, size));
            offset += size;
        }
        return Optional.of(new Plan(chunks, batch.size(), template.countSemantics()));
    }

    /**
     * Decomposes {@code rows} into power-of-two-sized chunks, each capped at {@code maxRowsPerChunk}, so
     * only a handful of distinct statement texts are ever produced regardless of batch size and the
     * server prepares and reuses a small set of plans. Greedy-largest yields the binary decomposition of
     * {@code rows} when the cap is not hit (for example 100 -> 64, 32, 4); rows beyond the cap are
     * emitted as full-cap blocks first (for example cap 64, 200 rows -> 64, 64, 64, 8).
     */
    static List<Integer> chunkSizes(int rows, int maxRowsPerChunk) {
        int maxBlock = Integer.highestOneBit(maxRowsPerChunk); // largest power of two <= the cap
        List<Integer> sizes = new ArrayList<>();
        int remaining = rows;
        while (remaining > 0) {
            int block = Math.min(Integer.highestOneBit(remaining), maxBlock);
            sizes.add(block);
            remaining -= block;
        }
        return sizes;
    }

    private static Chunk buildChunk(int[] sources, List<Object[]> batch, int offset, int rows) {
        List<Object> parameters = new ArrayList<>(rows * sources.length);
        for (int r = 0; r < rows; r++) {
            // Bind each tuple slot from its source parameter, verbatim: a setNull TypedNull sentinel is
            // passed through as-is (unlike the array path, each scalar carries its own type), so a column
            // that is null across the whole batch is fine here.
            Object[] row = batch.get(offset + r);
            for (int source : sources) {
                parameters.add(row[source]);
            }
        }
        return new Chunk(parameters, rows);
    }

    /**
     * The multi-row {@code VALUES} SQL for a chunk of {@code rowCount} rows, still with {@code ?}
     * placeholders (to run through the normal parser): {@code prefix + " " + tuple + ", " + tuple +
     * ... + suffix}, one {@code (?, ?, ...)} tuple per row. It depends only on the (per-statement
     * cached) template and the row count, so the executor caches it -- and its parse -- per row count
     * instead of rebuilding both on every flush (N5.7). Row counts are powers of two, so a statement
     * sees only a handful of distinct values.
     */
    static String chunkSql(ValuesTemplate template, int rowCount) {
        String tuple = tuple(template.tupleParameterCount());
        StringBuilder sql = new StringBuilder(template.prefix().length()
                + rowCount * (tuple.length() + 2)
                + template.suffix().length()
                + 2);
        sql.append(template.prefix());
        for (int r = 0; r < rowCount; r++) {
            sql.append(r == 0 ? " " : ", ").append(tuple);
        }
        if (!template.suffix().isEmpty()) {
            sql.append(' ').append(template.suffix());
        }
        return sql.toString();
    }

    private static String tuple(int placeholders) {
        StringBuilder b = new StringBuilder(placeholders * 3 + 2);
        b.append('(');
        for (int i = 0; i < placeholders; i++) {
            if (i > 0) {
                b.append(", ");
            }
            b.append('?');
        }
        b.append(')');
        return b.toString();
    }
}
