package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Small {@code pg_catalog} lookups shared by the JDBC layer. */
final class CatalogLookups {

    private CatalogLookups() {}

    /**
     * Whether a source column is filled from a sequence, which is what
     * {@code ResultSetMetaData.isAutoIncrement} asks. Two shapes count, and PostgreSQL records them
     * differently: an identity column ({@code GENERATED ... AS IDENTITY}, PG 10+) is marked on the
     * attribute itself, while a {@code serial} column is an ordinary integer whose default happens
     * to be {@code nextval(...)}. The default is read through {@code pg_get_expr} rather than
     * {@code pg_attrdef.adsrc}, which PG 12 removed.
     *
     * @param supportsIdentity whether the server has {@code pg_attribute.attidentity} (PG 10+);
     *     naming it on an older server is a syntax error, not an empty result
     */
    static boolean isSequenceBacked(Connection connection, int tableOid, int attributeNumber, boolean supportsIdentity)
            throws SQLException {
        String identity = supportsIdentity ? "a.attidentity <> ''" : "false";
        String sql = "SELECT " + identity
                + " OR COALESCE(pg_catalog.pg_get_expr(d.adbin, d.adrelid), '') LIKE 'nextval(%'"
                + " FROM pg_catalog.pg_attribute a"
                + " LEFT JOIN pg_catalog.pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum"
                + " WHERE a.attrelid = ? AND a.attnum = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, tableOid);
            ps.setInt(2, attributeNumber);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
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
