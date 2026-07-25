package org.postgresql.client.jdbc;

/**
 * The result of rewriting a JDBC SQL string into PostgreSQL-native SQL (C23.2).
 *
 * <p>JDBC uses {@code ?} positional placeholders and brace-delimited escape syntax; the
 * PostgreSQL wire protocol uses {@code $1..$n} placeholders and has no escape syntax. The
 * {@link SqlParser} converts one into the other, skipping {@code ?} that appear inside string
 * literals, quoted identifiers, comments, and dollar-quoted bodies.
 *
 * @param nativeSql the rewritten SQL with {@code $n} placeholders and escapes expanded
 * @param parameterCount the number of {@code ?} placeholders that were rewritten
 * @param multiStatement whether the text contains more than one top-level statement
 */
public record ParsedSql(String nativeSql, int parameterCount, boolean multiStatement) {}
