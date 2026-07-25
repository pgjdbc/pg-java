package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import org.junit.jupiter.api.Test;

/**
 * {@code PreparedStatement#toString()} renders the SQL with parameter values interpolated,
 * matching pgjdbc (its suite pins the exact spellings): byte[] as a hex bytea literal, strings as
 * parenthesized quoted literals, unset and stream-sourced parameters as {@code ?}, and a pending
 * batch as every queued set joined with {@code ;\n}.
 */
class PreparedStatementToStringIT extends AbstractJdbcPostgresIT {

    @Test
    void rendersValuesUnsetAndStreams() throws Exception {
        try (Connection conn = connect();
                PreparedStatement ps = conn.prepareStatement("INSERT INTO t VALUES (?,?,?)")) {
            ps.setBytes(1, new byte[] {0, 1, 2, 3});
            assertEquals("INSERT INTO t VALUES ('\\x00010203'::bytea,?,?)", ps.toString());

            ps.setString(2, "te'st");
            ps.setInt(3, 42);
            assertEquals("INSERT INTO t VALUES ('\\x00010203'::bytea,('te''st'),42)", ps.toString());

            // A stream-sourced parameter renders as ?, as pgjdbc's does.
            ps.setBinaryStream(1, new ByteArrayInputStream(new byte[] {9}));
            assertEquals("INSERT INTO t VALUES (?,('te''st'),42)", ps.toString());

            // Rebinding from a non-stream source renders again.
            ps.setNull(1, java.sql.Types.BINARY);
            assertEquals("INSERT INTO t VALUES (NULL,('te''st'),42)", ps.toString());
        }
    }

    @Test
    void rendersEveryBatchedParameterSet() throws Exception {
        try (Connection conn = connect();
                PreparedStatement ps = conn.prepareStatement("INSERT INTO t VALUES (?,?)")) {
            ps.setBytes(1, new byte[] {0, 1});
            ps.setString(2, "line1");
            ps.addBatch();
            ps.setBytes(1, new byte[] {0, 1, 2});
            ps.setString(2, "line2");
            ps.addBatch();
            assertEquals(
                    "INSERT INTO t VALUES ('\\x0001'::bytea,('line1'));\n"
                            + "INSERT INTO t VALUES ('\\x000102'::bytea,('line2'))",
                    ps.toString());
        }
    }

    @Test
    void placeholdersInsideQuotesAndCommentsAreNotInterpolated() throws Exception {
        try (Connection conn = connect();
                PreparedStatement ps = conn.prepareStatement("SELECT '?', \"a?b\", $tag$ ? $tag$, ? -- trailing ?")) {
            ps.setInt(1, 7);
            assertEquals("SELECT '?', \"a?b\", $tag$ ? $tag$, 7 -- trailing ?", ps.toString());
        }
    }
}
