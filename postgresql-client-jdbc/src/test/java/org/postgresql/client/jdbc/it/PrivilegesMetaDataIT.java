package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * getTablePrivileges and getColumnPrivileges on every supported server: the owner's default grants
 * for a table with no ACL (acldefault, or its 9.1 stand-in), and an explicit grant to PUBLIC.
 */
class PrivilegesMetaDataIT extends AbstractJdbcPostgresIT {

    private static void exec(Connection con, String sql) throws SQLException {
        try (Statement st = con.createStatement()) {
            st.execute(sql);
        }
    }

    private static String currentUser(Connection con) throws SQLException {
        try (Statement st = con.createStatement();
                ResultSet rs = st.executeQuery("SELECT current_user")) {
            assertTrue(rs.next());
            return rs.getString(1);
        }
    }

    /** "grantee privilege" pairs of a privileges result set. */
    private static Set<String> grants(ResultSet rs) throws SQLException {
        try (rs) {
            Set<String> grants = new HashSet<>();
            while (rs.next()) {
                grants.add(rs.getString("GRANTEE") + " " + rs.getString("PRIVILEGE"));
            }
            return grants;
        }
    }

    @Test
    void ownerDefaultGrantsAreReported() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP TABLE IF EXISTS priv_default");
            exec(con, "CREATE TABLE priv_default (a int)");
            String owner = currentUser(con);

            Set<String> table = grants(con.getMetaData().getTablePrivileges(null, "public", "priv_default"));
            assertTrue(table.contains(owner + " SELECT"), table.toString());
            assertTrue(table.contains(owner + " TRUNCATE"), table.toString());

            Set<String> column = grants(con.getMetaData().getColumnPrivileges(null, "public", "priv_default", "a"));
            assertTrue(column.contains(owner + " SELECT"), column.toString());
            assertTrue(column.contains(owner + " UPDATE"), column.toString());
            exec(con, "DROP TABLE priv_default");
        }
    }

    @Test
    void anExplicitGrantToPublicIsReported() throws SQLException {
        try (Connection con = connect()) {
            exec(con, "DROP TABLE IF EXISTS priv_public");
            exec(con, "CREATE TABLE priv_public (a int)");
            exec(con, "GRANT SELECT ON priv_public TO PUBLIC");

            Set<String> table = grants(con.getMetaData().getTablePrivileges(null, "public", "priv_public"));
            assertTrue(table.contains("PUBLIC SELECT"), table.toString());

            Set<String> column = grants(con.getMetaData().getColumnPrivileges(null, "public", "priv_public", "a"));
            assertTrue(column.contains("PUBLIC SELECT"), column.toString());
            exec(con, "DROP TABLE priv_public");
        }
    }
}
