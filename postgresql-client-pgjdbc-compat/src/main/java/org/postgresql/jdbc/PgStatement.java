package org.postgresql.jdbc;

import java.sql.Statement;
import org.postgresql.PGStatement;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.jdbc.PgStatement}. In pgjdbc this is the
 * concrete statement implementation; ported code reaches it with
 * {@code statement.unwrap(org.postgresql.jdbc.PgStatement.class)} to call the vendor methods (most
 * often {@link PGStatement#setPrepareThreshold(int)}). Like {@link PgConnection}, the pg-java compat
 * driver exposes it as an interface unioning the JDBC {@link Statement} surface with the
 * {@link PGStatement} vendor ring, so the unwrap yields the same proxy and every method it declares
 * is already served. Members are added here only as ported code needs them.
 */
public interface PgStatement extends Statement, PGStatement {}
