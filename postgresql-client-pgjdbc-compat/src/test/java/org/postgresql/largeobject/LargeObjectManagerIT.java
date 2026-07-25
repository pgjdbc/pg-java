package org.postgresql.largeobject;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.PGConnection;
import org.postgresql.it.AbstractCompatPostgresIT;

/**
 * The compat large-object ring against a real server (N4.3 follow-up: the shim was previously
 * compile/constant-tested only). Exercises the pgjdbc idiom: unwrap {@link PGConnection}, get the
 * {@link LargeObjectManager}, and run LO round-trips inside a transaction.
 */
@Timeout(60)
class LargeObjectManagerIT extends AbstractCompatPostgresIT {

    private static LargeObjectManager manager(Connection conn) throws SQLException {
        return conn.unwrap(PGConnection.class).getLargeObjectAPI();
    }

    @Test
    void createWriteReadSeekSizeRoundTrip() throws Exception {
        // The round-trip drives size64/seek64/tell64, whose fastpath functions are 9.3+.
        assumeServerAtLeast("the 64-bit large-object functions", 9, 3);
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            LargeObjectManager lom = manager(conn);
            long oid = lom.createLO(LargeObjectManager.READWRITE);
            byte[] payload = "compat large object".getBytes(StandardCharsets.UTF_8);

            try (LargeObject lo = lom.open(oid)) {
                lo.write(payload);
                assertEquals(payload.length, lo.tell());
                assertEquals(payload.length, lo.size());
                assertEquals(payload.length, lo.size64());
                // size() restores the position it probed from.
                assertEquals(payload.length, lo.tell());

                lo.seek(7);
                assertArrayEquals("large".getBytes(StandardCharsets.UTF_8), lo.read(5));

                // The offset write overload and the buffer read overload.
                lo.seek64(0, LargeObject.SEEK_SET);
                lo.write("XY-ignored".getBytes(StandardCharsets.UTF_8), 0, 2);
                lo.seek(0);
                byte[] buffer = new byte[8];
                assertEquals(8, lo.read(buffer, 0, 8));
                assertArrayEquals("XYmpat l".getBytes(StandardCharsets.UTF_8), buffer);

                // 64-bit tell agrees with the position the reads left behind, and SEEK_END
                // lands on the real end of the data.
                assertEquals(8, lo.tell64());
                assertEquals(8, lo.tell());
                lo.seek64(0, LargeObject.SEEK_END);
                assertEquals(payload.length, lo.tell64());
            }
            conn.commit();

            // The object persists; unlink removes it and a later open fails.
            conn.setAutoCommit(false);
            try (LargeObject lo = lom.open(oid, LargeObjectManager.READ)) {
                assertEquals("XYmpat", new String(lo.read(6), StandardCharsets.UTF_8));
            }
            lom.unlink(oid);
            conn.commit();
            assertThrows(SQLException.class, () -> lom.open(oid));
            conn.rollback();
        }
    }

    @Test
    void deleteAliasRemovesTheObject() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            LargeObjectManager lom = manager(conn);
            long oid = lom.createLO();
            lom.delete(oid);
            conn.commit();
            // Server-side catalog confirms the object is gone.
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("select count(*) from pg_largeobject_metadata where oid = " + oid)) {
                assertTrue(rs.next());
                assertEquals(0, rs.getLong(1));
            }
            conn.commit();
        }
    }

    @Test
    void longOidRoundTripsThroughTheHandle() throws Exception {
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            LargeObjectManager lom = manager(conn);
            long oid = lom.createLO();
            try (LargeObject lo = lom.open(oid)) {
                assertEquals(oid, lo.getLongOID());
            }
            lom.unlink(oid);
            conn.commit();
        }
    }
}
