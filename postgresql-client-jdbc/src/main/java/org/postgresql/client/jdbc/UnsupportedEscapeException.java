package org.postgresql.client.jdbc;

/**
 * Thrown by {@link SqlParser} when JDBC escape processing meets an escape clause it does not
 * support (e.g. {@code {limit 10}}). It extends {@link IllegalArgumentException} so it stays
 * unchecked -- it must travel through non-throwing internal helpers and constructors -- while
 * remaining a distinct type the JDBC boundary maps to a {@link java.sql.SQLSyntaxErrorException}
 * (SQLSTATE 42601) rather than letting a raw {@code IllegalArgumentException} escape a JDBC call
 * (analysis-013 F8). {@link PgSqlExceptions#wrap} performs that mapping.
 */
final class UnsupportedEscapeException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    UnsupportedEscapeException(String message) {
        super(message);
    }
}
