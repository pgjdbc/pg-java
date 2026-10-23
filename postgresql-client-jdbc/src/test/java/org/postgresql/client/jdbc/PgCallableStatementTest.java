package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The callable-statement argument selection (analysis-005 F1): a registered OUT parameter that was
 * also bound is INOUT and its input value must be sent as a call argument; only a registered and
 * never-bound (OUT-only) parameter is omitted from the call signature.
 *
 * <p>The {@code CALL} form (N3.9) selects differently, because a procedure takes an argument for
 * every parameter it declares.
 */
class PgCallableStatementTest {

    @Test
    void boundInoutParameterIsSentAsAnArgument() throws SQLException {
        // fn(IN a, INOUT b): both indices are bound, index 2 is also registered OUT.
        List<Object> args = selectArguments(2, Set.of(2), new boolean[] {true, true}, new Object[] {"a", "b"});
        assertEquals(List.of("a", "b"), args);
    }

    @Test
    void outOnlyParameterIsOmittedFromTheArguments() throws SQLException {
        // fn(IN a, OUT c): index 2 is registered and never bound.
        List<Object> args = selectArguments(2, Set.of(2), new boolean[] {true, false}, new Object[] {"a", null});
        assertEquals(List.of("a"), args);
    }

    @Test
    void mixedInInoutAndOutKeepDeclarationOrder() throws SQLException {
        // fn(IN a, INOUT b, OUT c, IN d): arguments are a, b, d in order.
        List<Object> args = selectArguments(
                4, Set.of(2, 3), new boolean[] {true, true, false, true}, new Object[] {"a", "b", null, "d"});
        assertEquals(List.of("a", "b", "d"), args);
    }

    @Test
    void unboundInParameterIsRejected() {
        SQLException e = assertThrows(
                SQLException.class,
                () -> selectArguments(2, Set.of(), new boolean[] {true, false}, new Object[] {"a", null}));
        assertEquals("parameter 2 is not set", e.getMessage());
    }

    // -- The CALL form (N3.9): every parameter is an argument, an OUT-only one as NULL. --

    @Test
    void callSendsAnOutOnlyParameterAsNull() throws SQLException {
        // p(IN a, OUT b): CALL takes an argument for b too, and does not evaluate it.
        List<Object> args = callArguments(2, Set.of(2), new boolean[] {true, false}, new Object[] {"a", null});
        assertEquals(2, args.size());
        assertEquals("a", args.get(0));
        assertNull(args.get(1));
    }

    @Test
    void callSendsABoundInoutParameterAsItsInputValue() throws SQLException {
        // p(INOUT a, OUT b): a is registered and bound, so its input value goes on the wire.
        List<Object> args = callArguments(2, Set.of(1, 2), new boolean[] {true, false}, new Object[] {21, null});
        assertEquals(2, args.size());
        assertEquals(21, args.get(0));
        assertNull(args.get(1));
    }

    @Test
    void callKeepsDeclarationOrderAcrossInInoutAndOut() throws SQLException {
        // p(IN a, INOUT b, OUT c, IN d): four arguments, the OUT one null, order preserved.
        List<Object> args = callArguments(
                4, Set.of(2, 3), new boolean[] {true, true, false, true}, new Object[] {"a", "b", null, "d"});
        assertEquals(java.util.Arrays.asList("a", "b", null, "d"), args);
    }

    /** An unregistered, unbound parameter is a caller mistake in either form. */
    @Test
    void callRejectsAnUnsetInParameter() {
        SQLException e = assertThrows(
                SQLException.class,
                () -> callArguments(2, Set.of(2), new boolean[] {false, false}, new Object[] {null, null}));
        assertTrue(e.getMessage().contains("parameter 1"), e.getMessage());
    }

    /** The values sent for {@code n} bare {@code ?} arguments under SELECT. */
    private static List<Object> selectArguments(int n, Set<Integer> out, boolean[] bound, Object[] parameters)
            throws SQLException {
        return values(n, false, out, bound, parameters);
    }

    /** The values sent for {@code n} bare {@code ?} arguments under CALL. */
    private static List<Object> callArguments(int n, Set<Integer> out, boolean[] bound, Object[] parameters)
            throws SQLException {
        return values(n, true, out, bound, parameters);
    }

    private static List<Object> values(int n, boolean call, Set<Integer> out, boolean[] bound, Object[] parameters)
            throws SQLException {
        List<Object> values = new ArrayList<>();
        CallArguments.rebuild(String.join(", ", Collections.nCopies(n, "?")), call, out, bound, parameters, values);
        return values;
    }
}
