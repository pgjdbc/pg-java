package org.postgresql.jdbc;

import java.sql.Connection;
import org.postgresql.PGConnection;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.jdbc.PgConnection}. In pgjdbc this is the
 * concrete connection implementation; ported code commonly reaches it with
 * {@code connection.unwrap(org.postgresql.jdbc.PgConnection.class)} to call the vendor methods (e.g.
 * the widened {@link PGConnection#createArrayOf(String, Object)} for primitive arrays, or
 * {@link PGConnection#getPreferQueryMode()}). The pg-java compat driver exposes it as an interface that
 * unions the JDBC {@link Connection} surface with the {@link PGConnection} vendor ring, so that unwrap
 * yields the same proxy and every method it declares is already served. Members are added here only as
 * ported code needs them.
 */
public interface PgConnection extends Connection, PGConnection {}
