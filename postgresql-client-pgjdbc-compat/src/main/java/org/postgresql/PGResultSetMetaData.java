package org.postgresql;

import java.sql.SQLException;
import org.postgresql.core.Field;

/**
 * The compat surface for pgjdbc's {@code PGResultSetMetaData}: the vendor extensions to
 * {@link java.sql.ResultSetMetaData}. Ported code casts result-set metadata to this interface to ask
 * what a column is <em>underneath</em> its alias, and which wire format its values arrived in.
 *
 * <p>The "base" names answer the source column, table and schema a column is a direct reference to.
 * A column that is an expression, literal, or aggregate has no source, and every method reports
 * {@code ""} for it rather than guessing -- as does a column whose source table has been dropped, or
 * one read through a connection that can no longer reach the catalog.
 *
 * <p>Unlike pgjdbc, the base names are resolved per metadata instance rather than cached for the
 * life of the connection. A rename between two statements is therefore visible immediately, where
 * pgjdbc keeps reporting the name it first saw.
 */
public interface PGResultSetMetaData {

    /**
     * The underlying column name of a query result, or {@code ""} when it is not a direct column
     * reference. This is the source column's name, so it differs from
     * {@link java.sql.ResultSetMetaData#getColumnLabel(int)} whenever the query aliases the column.
     *
     * @param column column position (1-based)
     */
    String getBaseColumnName(int column) throws SQLException;

    /**
     * The underlying table name of a query result, or {@code ""} when it is not a direct column
     * reference.
     *
     * @param column column position (1-based)
     */
    String getBaseTableName(int column) throws SQLException;

    /**
     * The underlying schema name of a query result, or {@code ""} when it is not a direct column
     * reference.
     *
     * @param column column position (1-based)
     */
    String getBaseSchemaName(int column) throws SQLException;

    /**
     * The wire format the server used for this column's values: {@link Field#TEXT_FORMAT} (0) or
     * {@link Field#BINARY_FORMAT} (1).
     *
     * @param column column position (1-based)
     */
    int getFormat(int column) throws SQLException;
}
