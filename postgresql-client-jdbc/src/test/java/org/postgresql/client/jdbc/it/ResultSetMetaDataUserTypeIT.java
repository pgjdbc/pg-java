package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Struct;
import java.sql.Types;
import org.junit.jupiter.api.Test;

/**
 * Metadata for types the static OID table does not know. A composite is a {@code Types.STRUCT} and a
 * user-defined array is a {@code Types.ARRAY}, but neither is distinguishable from its OID alone --
 * both are answered by resolving the type against the catalog, which is why this needs a server.
 */
class ResultSetMetaDataUserTypeIT extends AbstractJdbcPostgresIT {

    private static void createCompositeType(Statement stmt) throws SQLException {
        stmt.execute("DROP TABLE IF EXISTS rsmd_ut_holder");
        stmt.execute("DROP TYPE IF EXISTS rsmd_ut_point");
        stmt.execute("CREATE TYPE rsmd_ut_point AS (x int, y int)");
        stmt.execute("CREATE TABLE rsmd_ut_holder (p rsmd_ut_point, ps rsmd_ut_point[])");
    }

    private static void drop(Statement stmt) throws SQLException {
        stmt.execute("DROP TABLE IF EXISTS rsmd_ut_holder");
        stmt.execute("DROP TYPE IF EXISTS rsmd_ut_point");
    }

    @Test
    void compositeAndItsArrayReportStructAndArray() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            createCompositeType(stmt);
            try (ResultSet rs = stmt.executeQuery("SELECT p, ps FROM rsmd_ut_holder")) {
                ResultSetMetaData md = rs.getMetaData();
                assertEquals(Types.STRUCT, md.getColumnType(1));
                assertEquals("rsmd_ut_point", md.getColumnTypeName(1));
                assertEquals(Struct.class.getName(), md.getColumnClassName(1));

                assertEquals(Types.ARRAY, md.getColumnType(2));
            } finally {
                drop(stmt);
            }
        }
    }

    /**
     * The type has to resolve without a row ever being read: a prepared statement's describe-only
     * metadata is the case where the driver has an OID and nothing else.
     */
    @Test
    void anUnexecutedStatementStillResolvesTheComposite() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            createCompositeType(stmt);
            try (PreparedStatement ps = con.prepareStatement("SELECT p FROM rsmd_ut_holder")) {
                ResultSetMetaData md = ps.getMetaData();
                assertEquals(Types.STRUCT, md.getColumnType(1));
                assertEquals("rsmd_ut_point", md.getColumnTypeName(1));
            } finally {
                drop(stmt);
            }
        }
    }

    /** Metadata outlives the result set it described, so it must not need the rows to answer. */
    @Test
    void metaDataStillAnswersAfterTheResultSetIsClosed() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            createCompositeType(stmt);
            try (PreparedStatement ps = con.prepareStatement("SELECT p FROM rsmd_ut_holder")) {
                ResultSet rs = ps.executeQuery();
                rs.close();
                ResultSetMetaData md = ps.getMetaData();
                assertEquals(Types.STRUCT, md.getColumnType(1));
                assertEquals("rsmd_ut_point", md.getColumnTypeName(1));
            } finally {
                drop(stmt);
            }
        }
    }

    /** An enum is neither: it stays OTHER, but still reports its real catalog name. */
    @Test
    void anEnumKeepsTheGenericTypeCodeAndItsOwnName() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            stmt.execute("DROP TABLE IF EXISTS rsmd_ut_mood_holder");
            stmt.execute("DROP TYPE IF EXISTS rsmd_ut_mood");
            stmt.execute("CREATE TYPE rsmd_ut_mood AS ENUM ('ok', 'bad')");
            stmt.execute("CREATE TABLE rsmd_ut_mood_holder (m rsmd_ut_mood)");
            try (ResultSet rs = stmt.executeQuery("SELECT m FROM rsmd_ut_mood_holder")) {
                ResultSetMetaData md = rs.getMetaData();
                assertEquals(Types.OTHER, md.getColumnType(1));
                assertEquals("rsmd_ut_mood", md.getColumnTypeName(1));
            } finally {
                stmt.execute("DROP TABLE IF EXISTS rsmd_ut_mood_holder");
                stmt.execute("DROP TYPE IF EXISTS rsmd_ut_mood");
            }
        }
    }
}
