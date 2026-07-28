package org.postgresql.client.core;

/**
 * How a JDBC {@code {call ...}} escape is translated to SQL, mirroring pgjdbc's
 * {@code escapeSyntaxCallMode} knob.
 *
 * <p>PostgreSQL has two callable routine kinds and one escape syntax for both. A function is
 * invoked with {@code SELECT}, which is the only form that works before PostgreSQL 11; a procedure
 * (PG11+) is invoked with {@code CALL} and cannot be selected from. Nothing in the escape says
 * which kind the routine is, so the choice is a connection-level setting.
 *
 * <ul>
 *   <li>{@link #SELECT} (default) always emits {@code SELECT * FROM name(...)}. Works for
 *       functions on every supported server; a procedure fails.
 *   <li>{@link #CALL_IF_NO_RETURN} emits {@code CALL} for {@code {call p(...)}} and {@code SELECT}
 *       for the {@code {? = call f(...)}} return form, since a procedure has no return value. The
 *       usual choice for an application that calls both kinds.
 *   <li>{@link #CALL} always emits {@code CALL name(...)}, for an application that calls only
 *       procedures.
 * </ul>
 */
public enum EscapeSyntaxCallMode {
    SELECT,
    CALL_IF_NO_RETURN,
    CALL;

    /** Whether an escape with the given return form is translated to {@code CALL}. */
    public boolean usesCall(boolean hasReturnValue) {
        return this == CALL || (this == CALL_IF_NO_RETURN && !hasReturnValue);
    }

    /** Parses an {@code escapeSyntaxCallMode} value. */
    public static EscapeSyntaxCallMode fromString(String value) {
        return ConfigValues.parse("escapeSyntaxCallMode", value, "select, callIfNoReturn or call", v -> switch (v) {
            case "select" -> SELECT;
            case "callifnoreturn", "call-if-no-return" -> CALL_IF_NO_RETURN;
            case "call" -> CALL;
            default -> null;
        });
    }
}
