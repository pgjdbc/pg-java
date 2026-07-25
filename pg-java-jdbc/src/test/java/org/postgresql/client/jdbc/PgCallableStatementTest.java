package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The callable-statement argument selection (analysis-005 F1): a registered OUT parameter that was
 * also bound is INOUT and its input value must be sent as a call argument; only a registered and
 * never-bound (OUT-only) parameter is omitted from the call signature.
 */
class PgCallableStatementTest {

    @Test
    void boundInoutParameterIsSentAsAnArgument() throws SQLException {
        // fn(IN a, INOUT b): both indices are bound, index 2 is also registered OUT.
        List<Object> args =
                PgCallableStatement.callArguments(2, Set.of(2), new boolean[] {true, true}, new Object[] {"a", "b"});
        assertEquals(List.of("a", "b"), args);
    }

    @Test
    void outOnlyParameterIsOmittedFromTheArguments() throws SQLException {
        // fn(IN a, OUT c): index 2 is registered and never bound.
        List<Object> args =
                PgCallableStatement.callArguments(2, Set.of(2), new boolean[] {true, false}, new Object[] {"a", null});
        assertEquals(List.of("a"), args);
    }

    @Test
    void mixedInInoutAndOutKeepDeclarationOrder() throws SQLException {
        // fn(IN a, INOUT b, OUT c, IN d): arguments are a, b, d in order.
        List<Object> args = PgCallableStatement.callArguments(
                4, Set.of(2, 3), new boolean[] {true, true, false, true}, new Object[] {"a", "b", null, "d"});
        assertEquals(List.of("a", "b", "d"), args);
    }

    @Test
    void unboundInParameterIsRejected() {
        SQLException e = assertThrows(
                SQLException.class,
                () -> PgCallableStatement.callArguments(
                        2, Set.of(), new boolean[] {true, false}, new Object[] {"a", null}));
        assertEquals("parameter 2 is not set", e.getMessage());
    }
}
