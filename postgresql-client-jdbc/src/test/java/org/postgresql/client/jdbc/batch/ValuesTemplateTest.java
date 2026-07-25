package org.postgresql.client.jdbc.batch;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ValuesTemplateTest {

    private static final String PREFIX = "INSERT INTO t (a, b) VALUES";

    @Test
    void exposesPrefixSourcesSuffixAndCounts() {
        ValuesTemplate t = new ValuesTemplate(PREFIX, new int[] {0, 1}, "", CountSemantics.ONE_PER_ELEMENT);
        assertEquals(PREFIX, t.prefix());
        assertArrayEquals(new int[] {0, 1}, t.tupleParameterSources());
        assertEquals(2, t.tupleParameterCount());
        assertEquals("", t.suffix());
        assertEquals(CountSemantics.ONE_PER_ELEMENT, t.countSemantics());
    }

    @Test
    void defensivelyCopiesSourcesOnTheWayInAndOut() {
        int[] sources = {0, 1};
        ValuesTemplate t = new ValuesTemplate(PREFIX, sources, "", CountSemantics.ONE_PER_ELEMENT);

        sources[0] = 99; // mutating the caller's array must not change the record
        assertArrayEquals(new int[] {0, 1}, t.tupleParameterSources());

        int[] out = t.tupleParameterSources();
        out[0] = 99; // mutating a returned array must not change the record either
        assertArrayEquals(new int[] {0, 1}, t.tupleParameterSources());
        assertNotSame(t.tupleParameterSources(), t.tupleParameterSources());
    }

    @Test
    void allowsAReorderingMapping() {
        ValuesTemplate t = new ValuesTemplate(PREFIX, new int[] {1, 0}, "", CountSemantics.ONE_PER_ELEMENT);
        assertArrayEquals(new int[] {1, 0}, t.tupleParameterSources());
    }

    @Test
    void rejectsInvalidArguments() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ValuesTemplate(null, new int[] {0}, "", CountSemantics.ONE_PER_ELEMENT));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ValuesTemplate("  ", new int[] {0}, "", CountSemantics.ONE_PER_ELEMENT));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ValuesTemplate(PREFIX, null, "", CountSemantics.ONE_PER_ELEMENT));
        assertThrows(IllegalArgumentException.class, () -> new ValuesTemplate(PREFIX, new int[] {0}, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ValuesTemplate(PREFIX, new int[] {0}, null, CountSemantics.ONE_PER_ELEMENT));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ValuesTemplate(PREFIX, new int[] {0, -1}, "", CountSemantics.ONE_PER_ELEMENT));
    }

    @Test
    void rejectsAnEmptyTuple() {
        // Unlike an array rewrite, a VALUES tuple with zero placeholders is meaningless.
        assertThrows(
                IllegalArgumentException.class,
                () -> new ValuesTemplate(PREFIX, new int[0], "", CountSemantics.ONE_PER_ELEMENT));
    }
}
