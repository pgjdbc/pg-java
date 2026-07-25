package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Small {@code pg_catalog} lookups shared by the JDBC layer. */
final class CatalogLookups {

    private CatalogLookups() {}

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
