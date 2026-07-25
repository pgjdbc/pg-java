package org.postgresql.client.jdbc;

/**
 * A bound parameter value that knows its own SQL-literal rendering, used by
 * {@link java.sql.PreparedStatement#toString()}'s interpolated form. The pgjdbc compat layer's
 * {@code PGobject} implements this so vendor values render the way pgjdbc renders them (a quoted,
 * type-cast literal); values with no special rendering use the driver's defaults.
 */
public interface SqlLiteral {

    /** This value as a SQL literal, exactly as it should appear in the interpolated statement text. */
    String toSqlLiteral();
}
