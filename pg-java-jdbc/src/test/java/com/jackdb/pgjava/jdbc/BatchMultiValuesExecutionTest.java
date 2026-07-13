package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.TypedNull;
import com.jackdb.pgjava.jdbc.batch.BatchValuesRewriter;
import com.jackdb.pgjava.jdbc.batch.CountSemantics;
import com.jackdb.pgjava.jdbc.batch.InsertMultiValuesRewriter;
import com.jackdb.pgjava.jdbc.batch.ValuesTemplate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BatchMultiValuesExecutionTest {

    private static final BatchValuesRewriter INSERT = new InsertMultiValuesRewriter();

    /** The template {@link #INSERT} produces for {@code sql} with {@code parameterCount} placeholders. */
    private static ValuesTemplate template(String sql, int parameterCount) {
        return INSERT.rewrite(sql, parameterCount).orElseThrow();
    }

    // --- Chunk decomposition (power-of-two, capped) ----------------------------------------------

    @Test
    void decomposesRowsIntoPowerOfTwoBlocks() {
        assertEquals(List.of(1), BatchMultiValuesExecution.chunkSizes(1, 1000));
        assertEquals(List.of(8), BatchMultiValuesExecution.chunkSizes(8, 1000)); // exact power of two
        assertEquals(List.of(4, 1), BatchMultiValuesExecution.chunkSizes(5, 1000));
        assertEquals(List.of(4, 2, 1), BatchMultiValuesExecution.chunkSizes(7, 1000));
        assertEquals(List.of(64, 32, 4), BatchMultiValuesExecution.chunkSizes(100, 1000)); // 1100100b
    }

    @Test
    void capsChunksAtTheMaxRowsPerChunk() {
        // A power-of-two cap: rows beyond it are emitted as full-cap blocks first.
        assertEquals(List.of(64, 64, 64, 8), BatchMultiValuesExecution.chunkSizes(200, 64));
        // A non-power-of-two cap rounds down to the largest power of two <= it (50 -> 32).
        assertEquals(List.of(32, 32, 32, 4), BatchMultiValuesExecution.chunkSizes(100, 50));
    }

    // --- Plan building ---------------------------------------------------------------------------

    @Test
    void buildsOneMultiRowStatementForAPowerOfTwoBatch() {
        ValuesTemplate tmpl = template("INSERT INTO t (a, b) VALUES (?, ?)", 2);
        List<Object[]> batch = List.of(new Object[] {1, "x"}, new Object[] {2, "y"});
        Optional<BatchMultiValuesExecution.Plan> plan = BatchMultiValuesExecution.plan(tmpl, 2, batch);

        assertTrue(plan.isPresent());
        assertEquals(CountSemantics.ONE_PER_ELEMENT, plan.get().countSemantics());
        assertEquals(2, plan.get().totalElements());
        List<BatchMultiValuesExecution.Chunk> chunks = plan.get().chunks();
        assertEquals(1, chunks.size());
        assertEquals(
                "INSERT INTO t (a, b) VALUES (?, ?), (?, ?)",
                BatchMultiValuesExecution.chunkSql(tmpl, chunks.get(0).rowCount()));
        assertEquals(List.of(1, "x", 2, "y"), chunks.get(0).parameters()); // row-major
        assertEquals(2, chunks.get(0).rowCount());
    }

    @Test
    void splitsANonPowerOfTwoBatchIntoChunks() {
        ValuesTemplate tmpl = template("INSERT INTO t (a, b) VALUES (?, ?)", 2);
        List<Object[]> batch = List.of(new Object[] {1, "a"}, new Object[] {2, "b"}, new Object[] {3, "c"});
        Optional<BatchMultiValuesExecution.Plan> plan = BatchMultiValuesExecution.plan(tmpl, 2, batch);

        assertTrue(plan.isPresent());
        List<BatchMultiValuesExecution.Chunk> chunks = plan.get().chunks();
        assertEquals(2, chunks.size()); // 3 = 2 + 1
        assertEquals(
                "INSERT INTO t (a, b) VALUES (?, ?), (?, ?)",
                BatchMultiValuesExecution.chunkSql(tmpl, chunks.get(0).rowCount()));
        assertEquals(List.of(1, "a", 2, "b"), chunks.get(0).parameters());
        assertEquals(
                "INSERT INTO t (a, b) VALUES (?, ?)",
                BatchMultiValuesExecution.chunkSql(tmpl, chunks.get(1).rowCount()));
        assertEquals(List.of(3, "c"), chunks.get(1).parameters());
        assertEquals(3, plan.get().totalElements());
    }

    @Test
    void passesSetNullTypedNullThroughUnchanged() {
        // Unlike the array rewrite, each scalar carries its own type, so a TypedNull is bound as-is and
        // a column that is null across the whole batch is fine (no decline).
        TypedNull typedNull = new TypedNull(0);
        List<Object[]> batch = List.of(new Object[] {1, typedNull}, new Object[] {2, typedNull});
        Optional<BatchMultiValuesExecution.Plan> plan =
                BatchMultiValuesExecution.plan(template("INSERT INTO t (a, b) VALUES (?, ?)", 2), 2, batch);

        assertTrue(plan.isPresent());
        List<Object> params = plan.get().chunks().get(0).parameters();
        assertSame(typedNull, params.get(1)); // not normalized to null
        assertSame(typedNull, params.get(3));
    }

    // --- Chunk SQL (cached per row count by the executor) ----------------------------------------

    @Test
    void chunkSqlRepeatsTheTuplePerRow() {
        ValuesTemplate tmpl = template("INSERT INTO t (a, b) VALUES (?, ?)", 2);
        assertEquals("INSERT INTO t (a, b) VALUES (?, ?)", BatchMultiValuesExecution.chunkSql(tmpl, 1));
        assertEquals("INSERT INTO t (a, b) VALUES (?, ?), (?, ?)", BatchMultiValuesExecution.chunkSql(tmpl, 2));
        assertEquals(
                "INSERT INTO t (a, b) VALUES (?, ?), (?, ?), (?, ?), (?, ?)",
                BatchMultiValuesExecution.chunkSql(tmpl, 4));
        // Pure: the same template + row count always yields identical text (the cache key relies on it).
        assertEquals(BatchMultiValuesExecution.chunkSql(tmpl, 4), BatchMultiValuesExecution.chunkSql(tmpl, 4));
    }

    // --- Declines --------------------------------------------------------------------------------

    @Test
    void declinesAnEmptyBatch() {
        assertTrue(BatchMultiValuesExecution.plan(template("INSERT INTO t (a) VALUES (?)", 1), 1, List.of())
                .isEmpty());
    }

    @Test
    void declinesWhenATupleSourceIsOutOfRange() {
        ValuesTemplate bad =
                new ValuesTemplate("INSERT INTO t (a) VALUES", new int[] {5}, "", CountSemantics.ONE_PER_ELEMENT);
        assertTrue(BatchMultiValuesExecution.plan(bad, 2, List.<Object[]>of(new Object[] {1, 2}))
                .isEmpty());
    }

    @Test
    void declinesWhenOneRowAloneExceedsTheParameterCap() {
        int[] sources = new int[BatchMultiValuesExecution.MAX_BIND_PARAMETERS + 1];
        for (int i = 0; i < sources.length; i++) {
            sources[i] = i;
        }
        ValuesTemplate huge =
                new ValuesTemplate("INSERT INTO t (a) VALUES", sources, "", CountSemantics.ONE_PER_ELEMENT);
        Object[] wideRow = new Object[sources.length];
        assertTrue(BatchMultiValuesExecution.plan(huge, sources.length, List.<Object[]>of(wideRow))
                .isEmpty());
    }
}
