package org.postgresql.client.core;

/**
 * A SQL NULL parameter that carries an explicit PostgreSQL type OID. Binding a {@code TypedNull}
 * declares the parameter's type to the server (in {@code Parse}/{@code Bind}) instead of leaving it
 * unspecified, which matters where the server cannot infer the type from context (for example a
 * bare {@code SELECT $1} or an overloaded function). A plain Java {@code null} remains an untyped,
 * server-inferred NULL.
 *
 * <p>The JDBC layer uses this for {@code setNull(index, sqlType)}; native callers can bind one
 * directly when they know the intended type.
 *
 * @param typeOid the PostgreSQL type OID to declare (use {@code Oids.UNSPECIFIED} for none)
 */
public record TypedNull(int typeOid) {}
