package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Verifies {@code oid} columns decode on the server-prepared (binary) path (analysis-004 F9):
 * PostgreSQL's binary {@code oid} is 4 bytes unsigned, so it needs its own codec rather than
 * sharing int8's 8-byte decoder. With {@code prepareThreshold(1)}, the second execution of the
 * same SQL runs server-prepared with binary result formats.
 */
@Timeout(60)
class OidBinaryDecodeIT extends AbstractPostgresIT {

    @Test
    void oidColumnDecodesOnTheServerPreparedBinaryPath() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            String sql = "SELECT oid, relname FROM pg_class WHERE relname = 'pg_class'";
            for (int i = 0; i < 2; i++) { // the 2nd execution is server-prepared -> binary results
                try (PgResultStream rs = c.execute(sql, List.of())) {
                    assertTrue(rs.next(), "iteration " + i);
                    Long oid = rs.currentRow().getLong(1);
                    assertTrue(oid != null && oid > 0, "oid must decode on iteration " + i);
                    assertEquals("pg_class", rs.currentRow().getString(2));
                }
            }
        }
    }

    @Test
    void oidValuesAboveIntegerMaxDecodeUnsigned() {
        try (CoreConnection c =
                PgConnections.connect(connectionConfig().prepareThreshold(1).build())) {
            String sql = "SELECT 4294967294::oid";
            for (int i = 0; i < 2; i++) {
                try (PgResultStream rs = c.execute(sql, List.of())) {
                    assertTrue(rs.next(), "iteration " + i);
                    assertEquals(4294967294L, rs.currentRow().getLong(1), "iteration " + i);
                }
            }
        }
    }
}
