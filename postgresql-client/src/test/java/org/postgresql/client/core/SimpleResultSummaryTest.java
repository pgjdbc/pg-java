package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.message.CommandComplete;

class SimpleResultSummaryTest {

    private static CommandComplete interned(String tag) {
        for (CommandComplete cc : CommandComplete.commonInstances()) {
            if (cc.tag().equals(tag)) {
                return cc;
            }
        }
        throw new IllegalArgumentException("not an interned tag: " + tag);
    }

    @Test
    void primitiveAccessorReadsCountWithoutBoxing() {
        SimpleResultSummary update = SimpleResultSummary.of(interned("UPDATE 1"));
        assertEquals(1, update.affectedRowsOrElse(-1));
        assertEquals(OptionalLong.of(1), update.affectedRows());
        assertEquals("UPDATE", update.command());
        assertTrue(update.insertOid().isEmpty());
    }

    @Test
    void insertExposesOidAndCount() {
        SimpleResultSummary insert = SimpleResultSummary.of(interned("INSERT 0 1"));
        assertEquals(1, insert.affectedRowsOrElse(-1));
        assertEquals(OptionalLong.of(0), insert.insertOid());
        assertEquals("INSERT", insert.command());
    }

    @Test
    void primitiveAccessorFallsBackWhenNoCount() {
        SimpleResultSummary begin = SimpleResultSummary.of(interned("BEGIN"));
        assertFalse(begin.affectedRows().isPresent());
        assertEquals(42, begin.affectedRowsOrElse(42));
    }

    @Test
    void internedCompletionsMapToCachedSummaries() {
        // Task 9: the common CommandComplete tags are interned, so their summaries are cached too and
        // of() returns the same object each time instead of allocating a summary (plus OptionalLong).
        CommandComplete update = interned("UPDATE 1");
        assertSame(SimpleResultSummary.of(update), SimpleResultSummary.of(update));
    }

    @Test
    void uncommonCompletionsBuildFreshSummaries() {
        SimpleResultSummary big = SimpleResultSummary.of(new CommandComplete("UPDATE 5000"));
        assertEquals(5000, big.affectedRowsOrElse(-1));
        assertEquals("UPDATE", big.command());
    }

    @Test
    void emptyQueryIsAnEmptySingleton() {
        SimpleResultSummary empty = SimpleResultSummary.emptyQuery();
        assertSame(empty, SimpleResultSummary.emptyQuery());
        assertEquals("", empty.command());
        assertFalse(empty.affectedRows().isPresent());
        assertFalse(empty.insertOid().isPresent());
        assertEquals(7, empty.affectedRowsOrElse(7));
    }
}
