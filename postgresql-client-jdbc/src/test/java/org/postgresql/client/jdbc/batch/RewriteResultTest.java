package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class RewriteResultTest {

    private static final String SQL = "INSERT INTO t (a, b) SELECT * FROM unnest(?::int4[], ?::text[])";

    @Test
    void exposesSqlSourcesAndCounts() {
        RewriteResult result = new RewriteResult(SQL, new int[] {0, 1}, CountSemantics.ONE_PER_ELEMENT);
        assertEquals(SQL, result.sql());
        assertArrayEquals(new int[] {0, 1}, result.arrayParameterSources());
        assertEquals(2, result.arrayParameterCount());
        assertEquals(CountSemantics.ONE_PER_ELEMENT, result.countSemantics());
    }

    @Test
    void defensivelyCopiesSourcesOnTheWayInAndOut() {
        int[] sources = {0, 1};
        RewriteResult result = new RewriteResult(SQL, sources, CountSemantics.ONE_PER_ELEMENT);

        sources[0] = 99; // mutating the caller's array must not change the record
        assertArrayEquals(new int[] {0, 1}, result.arrayParameterSources());

        int[] out = result.arrayParameterSources();
        out[0] = 99; // mutating a returned array must not change the record either
        assertArrayEquals(new int[] {0, 1}, result.arrayParameterSources());
        assertNotSame(result.arrayParameterSources(), result.arrayParameterSources());
    }

    @Test
    void allowsAReorderingMapping() {
        // A rewrite whose array parameters draw from the original params in a different order.
        RewriteResult result = new RewriteResult(SQL, new int[] {1, 0}, CountSemantics.AGGREGATE_ONLY);
        assertArrayEquals(new int[] {1, 0}, result.arrayParameterSources());
    }

    @Test
    void rejectsInvalidArguments() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RewriteResult(null, new int[] {0}, CountSemantics.ONE_PER_ELEMENT));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RewriteResult("  ", new int[] {0}, CountSemantics.ONE_PER_ELEMENT));
        assertThrows(
                IllegalArgumentException.class, () -> new RewriteResult(SQL, null, CountSemantics.ONE_PER_ELEMENT));
        assertThrows(IllegalArgumentException.class, () -> new RewriteResult(SQL, new int[] {0}, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RewriteResult(SQL, new int[] {0, -1}, CountSemantics.ONE_PER_ELEMENT));
    }

    @Test
    void allowsEmptyMappingForAParameterlessRewrite() {
        RewriteResult result = new RewriteResult(SQL, new int[0], CountSemantics.ONE_PER_ELEMENT);
        assertEquals(0, result.arrayParameterCount());
    }
}
