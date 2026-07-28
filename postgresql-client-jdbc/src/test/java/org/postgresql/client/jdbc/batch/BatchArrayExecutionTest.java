package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.TypedNull;

class BatchArrayExecutionTest {

    private static final BatchArrayRewriter INSERT = new InsertArrayRewriter();

    /** The result {@link #INSERT} produces for {@code sql} with {@code parameterCount} placeholders. */
    private static RewriteResult result(String sql, int parameterCount) {
        return INSERT.rewrite(sql, parameterCount).orElseThrow();
    }

    @Test
    void transposesRowsIntoOneArrayPerColumn() {
        List<Object[]> batch = List.of(new Object[] {1, "x"}, new Object[] {2, "y"}, new Object[] {3, "z"});
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(result("INSERT INTO t (a, b) VALUES (?, ?)", 2), 2, batch);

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

        Optional<BatchArrayExecution.Plan> plan = BatchArrayExecution.plan(reordered, 2, batch);

        assertTrue(plan.isPresent());
        assertEquals(List.of(List.of("x", "y"), List.of(1, 2)), plan.get().arrayParameters());
    }

    @Test
    void passesThroughAggregateOnlyCountSemantics() {
        RewriteResult aggregate =
                new RewriteResult("DELETE FROM t WHERE id = ANY(?)", new int[] {0}, CountSemantics.AGGREGATE_ONLY);
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(aggregate, 1, List.of(new Object[] {1}, new Object[] {2}));
        assertTrue(plan.isPresent());
        assertEquals(CountSemantics.AGGREGATE_ONLY, plan.get().countSemantics());
    }

    @Test
    void declinesAnEmptyBatch() {
        assertTrue(BatchArrayExecution.plan(result("INSERT INTO t (a) VALUES (?)", 1), 1, List.of())
                .isEmpty());
    }

    @Test
    void declinesWhenAColumnIsEntirelyNull() {
        // Column 0 is null in every row: its array element type can't be inferred, so unnest() would
        // not resolve. The planner declines so the batch falls back to the per-element loop.
        List<Object[]> batch = List.of(new Object[] {null, "x"}, new Object[] {null, "y"});
        assertTrue(BatchArrayExecution.plan(result("INSERT INTO t (a, b) VALUES (?, ?)", 2), 2, batch)
                .isEmpty());
    }

    @Test
    void keepsAColumnThatIsOnlyPartlyNull() {
        // A column with at least one non-null value keeps its nulls; only an all-null column declines.
        List<Object[]> batch = List.of(new Object[] {1, null}, new Object[] {null, "y"});
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(result("INSERT INTO t (a, b) VALUES (?, ?)", 2), 2, batch);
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
        assertTrue(BatchArrayExecution.plan(result("INSERT INTO t (a, b) VALUES (?, ?)", 2), 2, batch)
                .isEmpty());
    }

    @Test
    void normalizesTypedNullToNullInAMixedColumn() {
        TypedNull typedNull = new TypedNull(0);
        List<Object[]> batch = List.of(new Object[] {1, typedNull}, new Object[] {2, "y"});
        Optional<BatchArrayExecution.Plan> plan =
                BatchArrayExecution.plan(result("INSERT INTO t (a, b) VALUES (?, ?)", 2), 2, batch);
        assertTrue(plan.isPresent());
        assertEquals(List.of(1, 2), plan.get().arrayParameters().get(0));
        assertEquals(Arrays.asList(null, "y"), plan.get().arrayParameters().get(1)); // TypedNull -> null
    }

    @Test
    void declinesWhenAParameterSourceIsOutOfRange() {
        RewriteResult badMapping = new RewriteResult(
                "INSERT INTO t (a) SELECT * FROM unnest(?)", new int[] {5}, CountSemantics.ONE_PER_ELEMENT);
        assertTrue(BatchArrayExecution.plan(badMapping, 2, List.<Object[]>of(new Object[] {1, 2}))
                .isEmpty());
    }

    /**
     * The rewritten SQL depends only on the statement, never on the batch: an array rewrite folds the
     * whole batch into array parameters, so the text is the same for one row and for a thousand. That
     * is what lets the prepared statement lex it once and reuse it across executeBatch calls (N5.7);
     * if this ever stopped holding, that cache would serve the wrong statement.
     */
    @Test
    void theRewrittenSqlDoesNotDependOnTheBatch() {
        RewriteResult rewrite = result("INSERT INTO t (a, b) VALUES (?, ?)", 2);
        String one = BatchArrayExecution.plan(rewrite, 2, List.<Object[]>of(new Object[] {1, "x"}))
                .orElseThrow()
                .rewrittenSql();
        List<Object[]> many = new java.util.ArrayList<>();
        for (int i = 0; i < 500; i++) {
            many.add(new Object[] {i, "v" + i});
        }
        String lots = BatchArrayExecution.plan(rewrite, 2, many).orElseThrow().rewrittenSql();

        assertEquals(one, lots);
        assertSame(rewrite.sql(), one, "the plan carries the cached rewrite's own string, not a rebuild");
    }
}
