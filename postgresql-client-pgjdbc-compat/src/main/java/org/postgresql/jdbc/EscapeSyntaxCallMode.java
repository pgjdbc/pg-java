package org.postgresql.jdbc;

/**
 * Controls the SQL emitted for the JDBC escape call syntax, re-implemented for source/binary
 * compatibility with {@code org.postgresql.jdbc.EscapeSyntaxCallMode}: {@code select} always uses
 * SELECT, {@code callIfNoReturn} uses CALL when there is no return parameter (otherwise SELECT), and
 * {@code call} always uses CALL. This mirrors the pgjdbc constants and wire values so code
 * referencing them (for example the {@code escapeSyntaxCallMode} connection property value) compiles
 * and runs unchanged.
 *
 * @see org.postgresql.PGProperty#ESCAPE_SYNTAX_CALL_MODE
 */
public enum EscapeSyntaxCallMode {
    SELECT("select"),
    CALL_IF_NO_RETURN("callIfNoReturn"),
    CALL("call");

    private final String value;

    EscapeSyntaxCallMode(String value) {
        this.value = value;
    }

    /**
     * Resolves a mode from its wire value, defaulting to {@link #SELECT} when unknown.
     *
     * @param mode the wire value (for example {@code "select"})
     * @return the matching mode, or {@link #SELECT}
     */
    public static EscapeSyntaxCallMode of(String mode) {
        for (EscapeSyntaxCallMode escapeSyntaxCallMode : values()) {
            if (escapeSyntaxCallMode.value.equals(mode)) {
                return escapeSyntaxCallMode;
            }
        }
        return SELECT;
    }

    public String value() {
        return value;
    }
}
