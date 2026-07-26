package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Small {@code pg_catalog} lookups shared by the JDBC layer. */
final class CatalogLookups {

    private CatalogLookups() {}

    /**
     * What a result column's source column in the catalog says about itself: whether it is
     * {@code NOT NULL}, and whether it is filled from a sequence.
     *
     * @param notNull the column is declared NOT NULL, so a value read from it is never SQL NULL
     * @param sequenceBacked the column is an identity column or a {@code serial}, which is what
     *     {@code ResultSetMetaData.isAutoIncrement} asks about
     */
    record SourceColumn(boolean notNull, boolean sequenceBacked) {}

    /**
     * Reads the source column's declaration. Both facts come from one row, so they are fetched
     * together rather than by two queries over the same {@code (attrelid, attnum)} pair.
     *
     * <p>The two sequence shapes are recorded differently by PostgreSQL: an identity column
     * ({@code GENERATED ... AS IDENTITY}, PG 10+) is marked on the attribute itself, while a
     * {@code serial} is an ordinary integer whose default happens to be {@code nextval(...)}. The
     * default is read through {@code pg_get_expr} rather than the {@code pg_attrdef.adsrc} that
     * PG 12 removed.
     *
     * @param supportsIdentity whether the server has {@code pg_attribute.attidentity} (PG 10+);
     *     naming it on an older server is a syntax error, not an empty result
     */
    static SourceColumn sourceColumn(Connection connection, int tableOid, int attributeNumber, boolean supportsIdentity)
            throws SQLException {
        String identity = supportsIdentity ? "a.attidentity <> ''" : "false";
        String sql = "SELECT a.attnotnull, " + identity
                + " OR COALESCE(pg_catalog.pg_get_expr(d.adbin, d.adrelid), '') LIKE 'nextval(%'"
                + " FROM pg_catalog.pg_attribute a"
                + " LEFT JOIN pg_catalog.pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum"
                + " WHERE a.attrelid = ? AND a.attnum = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, tableOid);
            ps.setInt(2, attributeNumber);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new SourceColumn(rs.getBoolean(1), rs.getBoolean(2)) : null;
            }
        }
    }

    /**
     * Resolves a table OID to its {@code {schema, table}} names via {@code pg_catalog}, or null
     * when the OID is unknown to the server.
     */
    static String[] tableName(Connection connection, int tableOid) throws SQLException {
        String sql = "SELECT n.nspname, c.relname FROM pg_catalog.pg_class c"
                + " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace WHERE c.oid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, tableOid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : null;
            }
        }
    }
}
