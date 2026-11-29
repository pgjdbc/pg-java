package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A {@code {call ...}} escape keeps the arguments as written, literals included. */
class CallArgumentsTest {

    private final List<Object> values = new ArrayList<>();

    private String rebuild(String text, boolean call, Set<Integer> out, Object... bound) throws SQLException {
        boolean[] isBound = new boolean[bound.length];
        for (int i = 0; i < bound.length; i++) {
            isBound[i] = bound[i] != null;
        }
        return CallArguments.rebuild(text, call, out, isBound, bound, values);
    }

    @Test
    void aCommentInAnArgumentKeepsItsNewline() throws SQLException {
        assertEquals("$1 -- c\n, 'l1\nl2'", rebuild("? -- c\n, 'l1\nl2'", false, Set.of(), "a"));
        values.clear();
        assertEquals("1 -- c\n, $1", rebuild("1 -- c\n, ?", false, Set.of(), "a"));
    }

    @Test
    void literalArgumentsAreKept() throws SQLException {
        assertEquals("$1, 1", rebuild("?, 1", false, Set.of(), "a"));
        assertEquals(List.of("a"), values);
    }

    @Test
    void expressionsKeepTheirPlaceholdersAsInParameters() throws SQLException {
        assertEquals(
                "$1 + 1, 'x, y', lower($2), ARRAY[1, 2]",
                rebuild("? + 1, 'x, y', lower(?), ARRAY[1, 2]", false, Set.of(), 5, "B"));
        assertEquals(List.of(5, "B"), values);
    }

    @Test
    void outOnlyParametersAreDroppedUnderSelectAndNullUnderCall() throws SQLException {
        // f(IN ?, 42, OUT ?): placeholder 2 is OUT-only.
        assertEquals("$1, 42", rebuild("?, 42, ?", false, Set.of(2), "a", null));
        values.clear();
        assertEquals("$1, 42, $2", rebuild("?, 42, ?", true, Set.of(2), "a", null));
        assertEquals(Arrays.asList("a", null), values);
    }

    @Test
    void quotedQuestionMarksAndCommentsAreNotPlaceholders() throws SQLException {
        assertEquals(
                "'?', \"a?\", $$?,$$, $1 /* ?, */", rebuild("'?', \"a?\", $$?,$$, ? /* ?, */", false, Set.of(), "v"));
        assertEquals(List.of("v"), values);
    }

    @Test
    void doubledQuestionMarkIsALiteral() throws SQLException {
        assertEquals("$1 ? 'k'", rebuild("? ?? 'k'", false, Set.of(), "{}"));
    }

    @Test
    void emptyArgumentListStaysEmpty() throws SQLException {
        assertEquals("", rebuild("", false, Set.of()));
        assertEquals("", rebuild("  ", true, Set.of()));
    }
}
