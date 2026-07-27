package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * {@code getColumnClassName} names the class {@code getObject} manufactures. That is a contract
 * between two methods, so the only assertion worth making is that they agree -- pinning either one
 * to a literal would let them drift apart while both tests still passed.
 */
class ResultSetMetaDataClassNameIT extends AbstractJdbcPostgresIT {

    private static final String COLUMNS = "b boolean, i2 int2, i4 int4, i8 int8, n numeric(10,2),"
            + " r real, f float8, c char(3), v varchar(3), t text, by bytea, u uuid,"
            + " d date, tm time, tmz timetz, ts timestamp, tsz timestamptz,"
            + " mo money, iv interval, js json, jb jsonb, xm xml, ip inet";

    private static final String VALUES = "true, 2, 4, 8, 3.10, 3.14, 3.141, 'ccc', 'vc', 'tx',"
            + " '\\x0102'::bytea, '0b7f8f4a-3f60-4b3a-9d3a-2f7a1f6a5c11'::uuid,"
            + " '2004-04-09', '09:01:00', '11:11:00-01', '2004-04-09 09:01:00', '1999-09-19 14:23:12-09',"
            + " '12.34'::money, '1 day'::interval, '{}'::json, '{}'::jsonb, '<a/>'::xml, '10.0.0.1'::inet";

    @Test
    void everyColumnClassNameMatchesTheObjectItYields() throws SQLException {
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TEMP TABLE rsmd_classes (" + COLUMNS + ")");
            stmt.execute("INSERT INTO rsmd_classes VALUES (" + VALUES + ")");
            try (ResultSet rs = stmt.executeQuery("SELECT * FROM rsmd_classes")) {
                ResultSetMetaData md = rs.getMetaData();
                assertTrue(rs.next());
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    Object value = rs.getObject(i);
                    int column = i;
                    assertEquals(
                            value.getClass().getName(),
                            md.getColumnClassName(i),
                            () -> "column " + column + " (" + describe(md, column) + ")");
                }
            }
        }
    }

    /** A column's name and type, for the assertion message; never the reason a test fails. */
    private static String describe(ResultSetMetaData md, int column) {
        try {
            return md.getColumnName(column) + " " + md.getColumnTypeName(column);
        } catch (SQLException e) {
            return "column " + column;
        }
    }
}
