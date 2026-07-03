package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.TypedNull;
import com.jackdb.pgjava.jdbc.batch.BatchArrayRewriter;
import com.jackdb.pgjava.jdbc.batch.CountSemantics;
import com.jackdb.pgjava.jdbc.batch.InsertArrayRewriter;
import com.jackdb.pgjava.jdbc.batch.RewriteResult;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class BatchArrayExecutionTest {

    private static final BatchArrayRewriter INSERT = new InsertArrayRewriter();

    /** A rewriter that always returns a fixed result, to drive planner edge cases directly. */
    private static BatchArrayRewriter fixed(RewriteResult result) {
        return new BatchArrayRewriter() {
            @Override
            public String id() {
                return "test/fixed@1";
            }

            @Override
            public Optional<RewriteResult> rewrite(String sql, int parameterCount) {
                return Optional.of(result);
            }
        };
    }

    private static BatchArrayRewriter declining() {
        return new BatchArrayRewriter() {
            @Override
            public String id() {
                return "test/declining@1";
            }

            @Override
            public Optional<RewriteResult> rewrite(String sql, int parameterCount) {
                return Optional.empty();
            }
        };
    }

    @Test
    void transposesRowsIntoOneArrayPerColumn() {
        List<Object[]> batch = List.of(new Object[] {1, "x"}, new Object[] {2, "y"}, new Object[] {3, "z"});
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(INSERT, "INSERT INTO t (a, b) VALUES (?, ?)", 2, batch);

        assertTrue(plan.isPresent());
        assertEquals(
                "INSERT INTO t (a, b) SELECT * FROM unnest(?, ?)", plan.get().rewrittenSql());
        assertEquals(CountSemantics.ONE_PER_ELEMENT, plan.get().countSemantics());
        assertEquals(
                List.of(List.of(1, 2, 3), List.of("x", "y", "z")), plan.get().arrayParameters());
    }

    @Test
    void honoursTheParameterSourceMappingOrder() {
        // sources [1, 0] means array 0 draws from original parameter 1, array 1 from parameter 0.
        RewriteResult reordered = new RewriteResult(
                "INSERT INTO t (b, a) SELECT * FROM unnest(?, ?)", new int[] {1, 0}, CountSemantics.ONE_PER_ELEMENT);
        List<Object[]> batch = List.of(new Object[] {1, "x"}, new Object[] {2, "y"});

        Optional<BatchArrayExecution.Plan> plan = BatchArrayExecution.plan(fixed(reordered), "anything", 2, batch);

        assertTrue(plan.isPresent());
        assertEquals(List.of(List.of("x", "y"), List.of(1, 2)), plan.get().arrayParameters());
    }

    @Test
    void passesThroughAggregateOnlyCountSemantics() {
        RewriteResult aggregate =
                new RewriteResult("DELETE FROM t WHERE id = ANY(?)", new int[] {0}, CountSemantics.AGGREGATE_ONLY);
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(fixed(aggregate), "x", 1, List.of(new Object[] {1}, new Object[] {2}));
        assertTrue(plan.isPresent());
        assertEquals(CountSemantics.AGGREGATE_ONLY, plan.get().countSemantics());
    }

    @Test
    void declinesWhenTheRewriterDeclines() {
        assertTrue(BatchArrayExecution.plan(declining(), "x", 1, List.<Object[]>of(new Object[] {1}))
                .isEmpty());
    }

    @Test
    void declinesAnEmptyBatch() {
        assertTrue(BatchArrayExecution.plan(INSERT, "INSERT INTO t (a) VALUES (?)", 1, List.of())
                .isEmpty());
    }

    @Test
    void declinesWhenAColumnIsEntirelyNull() {
        // Column 0 is null in every row: its array element type can't be inferred, so unnest() would
        // not resolve. The planner declines so the batch falls back to the per-element loop.
        List<Object[]> batch = List.of(new Object[] {null, "x"}, new Object[] {null, "y"});
        assertTrue(BatchArrayExecution.plan(INSERT, "INSERT INTO t (a, b) VALUES (?, ?)", 2, batch)
                .isEmpty());
    }

    @Test
    void keepsAColumnThatIsOnlyPartlyNull() {
        // A column with at least one non-null value keeps its nulls; only an all-null column declines.
        List<Object[]> batch = List.of(new Object[] {1, null}, new Object[] {null, "y"});
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(INSERT, "INSERT INTO t (a, b) VALUES (?, ?)", 2, batch);
        assertTrue(plan.isPresent());
        assertEquals(Arrays.asList(1, null), plan.get().arrayParameters().get(0));
        assertEquals(Arrays.asList(null, "y"), plan.get().arrayParameters().get(1));
    }

    @Test
    void treatsSetNullTypedNullAsNullAndDeclinesAnAllNullColumn() {
        // JDBC setNull(...) stores a TypedNull sentinel, not Java null; an all-TypedNull column is
        // still all-null and must decline (its array element type can't be inferred).
        TypedNull typedNull = new TypedNull(0);
        List<Object[]> batch = List.of(new Object[] {typedNull, "x"}, new Object[] {typedNull, "y"});
        assertTrue(BatchArrayExecution.plan(INSERT, "INSERT INTO t (a, b) VALUES (?, ?)", 2, batch)
                .isEmpty());
    }

    @Test
    void normalizesTypedNullToNullInAMixedColumn() {
        TypedNull typedNull = new TypedNull(0);
        List<Object[]> batch = List.of(new Object[] {1, typedNull}, new Object[] {2, "y"});
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(INSERT, "INSERT INTO t (a, b) VALUES (?, ?)", 2, batch);
        assertTrue(plan.isPresent());
        assertEquals(List.of(1, 2), plan.get().arrayParameters().get(0));
        assertEquals(Arrays.asList(null, "y"), plan.get().arrayParameters().get(1)); // TypedNull -> null
    }

    @Test
    void declinesWhenAParameterSourceIsOutOfRange() {
        RewriteResult badMapping = new RewriteResult(
                "INSERT INTO t (a) SELECT * FROM unnest(?)", new int[] {5}, CountSemantics.ONE_PER_ELEMENT);
        assertTrue(BatchArrayExecution.plan(fixed(badMapping), "x", 2, List.<Object[]>of(new Object[] {1, 2}))
                .isEmpty());
    }
}
