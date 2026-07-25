package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * Parameter binding must send the PostgreSQL type that matches the JDBC setter, so overload
 * resolution picks the same function pgjdbc would. setByte/setShort bind as int2 (smallint), not
 * int4 (analysis-013 A9-F4): with both f(smallint) and f(integer) defined, an int2 argument
 * resolves to the smallint form.
 */
class PreparedParameterTypesIT extends AbstractJdbcPostgresIT {

    @Test
    void setShortAndSetByteResolveTheSmallintOverload() throws SQLException {
        try (Connection con = connect()) {
            try (Statement ddl = con.createStatement()) {
                // Cast the literals to text: an unknown-typed literal is not coerced to the
                // declared return type on older servers (observed on PostgreSQL 9.x), which
                // reject the body with "return type mismatch ... Actual return type is unknown".
                ddl.execute("create or replace function pgjava_a9f4(smallint) returns text"
                        + " as $$ select 'smallint'::text $$ language sql");
                ddl.execute("create or replace function pgjava_a9f4(integer) returns text"
                        + " as $$ select 'integer'::text $$ language sql");
            }
            try (PreparedStatement ps = con.prepareStatement("select pgjava_a9f4(?)")) {
                ps.setShort(1, (short) 5);
                assertEquals("smallint", single(ps), "setShort must bind int2, resolving f(smallint)");

                ps.setByte(1, (byte) 5);
                assertEquals("smallint", single(ps), "setByte must bind int2, resolving f(smallint)");

                ps.setInt(1, 5);
                assertEquals("integer", single(ps), "setInt must bind int4, resolving f(integer)");
            }
        }
    }

    private static String single(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getString(1);
        }
    }
}
