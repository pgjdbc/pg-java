package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * {@code getColumnClassName} names the class {@code getObject} manufactures. That is a contract
 * between two methods, so the only assertion worth making is that they agree -- pinning either one
 * to a literal would let them drift apart while both tests still passed.
 */
class ResultSetMetaDataClassNameIT extends AbstractJdbcPostgresIT {

    /**
     * One column of the round-trip table: its declaration, its literal, and the oldest server that
     * has the type. A type the server predates is dropped from the table rather than skipping the
     * whole case, so the supported floor (ADR-0004) still covers every type it does have.
     */
    private record Column(String declaration, String literal, int minVersionNum) {
        Column(String declaration, String literal) {
            this(declaration, literal, 0);
        }
    }

    private static final List<Column> COLUMNS = List.of(
            new Column("b boolean", "true"),
            new Column("i2 int2", "2"),
            new Column("i4 int4", "4"),
            new Column("i8 int8", "8"),
            new Column("n numeric(10,2)", "3.10"),
            new Column("r real", "3.14"),
            new Column("f float8", "3.141"),
            new Column("c char(3)", "'ccc'"),
            new Column("v varchar(3)", "'vc'"),
            new Column("t text", "'tx'"),
            new Column("by bytea", "'\\x0102'::bytea"),
            new Column("u uuid", "'0b7f8f4a-3f60-4b3a-9d3a-2f7a1f6a5c11'::uuid"),
            new Column("d date", "'2004-04-09'"),
            new Column("tm time", "'09:01:00'"),
            new Column("tmz timetz", "'11:11:00-01'"),
            new Column("ts timestamp", "'2004-04-09 09:01:00'"),
            new Column("tsz timestamptz", "'1999-09-19 14:23:12-09'"),
            new Column("mo money", "'12.34'::money"),
            new Column("iv interval", "'1 day'::interval"),
            new Column("js json", "'{}'::json", 902),
            new Column("jb jsonb", "'{}'::jsonb", 904),
            new Column("xm xml", "'<a/>'::xml"),
            new Column("ip inet", "'10.0.0.1'::inet"));

    @Test
    void everyColumnClassNameMatchesTheObjectItYields() throws SQLException {
        int version = serverVersionNum();
        List<Column> columns =
                COLUMNS.stream().filter(c -> version >= c.minVersionNum()).toList();
        String declarations = columns.stream().map(Column::declaration).collect(Collectors.joining(", "));
        String values = columns.stream().map(Column::literal).collect(Collectors.joining(", "));
        try (Connection con = connect();
                Statement stmt = con.createStatement()) {
            stmt.execute("CREATE TEMP TABLE rsmd_classes (" + declarations + ")");
            stmt.execute("INSERT INTO rsmd_classes VALUES (" + values + ")");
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
