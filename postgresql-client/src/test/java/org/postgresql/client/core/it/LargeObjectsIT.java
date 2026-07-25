package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgLargeObject;
import org.postgresql.client.core.PgResultStream;

/**
 * Large-object fastpath round-trips against a real server (Phase 19; first functional LO coverage,
 * analysis-005). Large objects are only valid inside a transaction.
 */
@Timeout(60)
class LargeObjectsIT extends AbstractPostgresIT {

    /** The inv_api open modes (package-private in core; the compat module exposes them as READ/WRITE). */
    private static final int READWRITE = 0x00020000 | 0x00040000;

    @Test
    void createWriteSeekReadUnlinkRoundTrip() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.begin();
            long oid = c.createLargeObject();
            byte[] payload = "hello large object".getBytes(StandardCharsets.UTF_8);
            try (PgLargeObject lo = c.openLargeObject(oid, READWRITE)) {
                assertEquals(payload.length, lo.write(payload));
                assertEquals(payload.length, lo.tell());
                assertEquals(6, lo.seek(6, 0 /* SEEK_SET */));
                assertArrayEquals("large".getBytes(StandardCharsets.UTF_8), lo.read(5));
            }
            c.commit();

            // The object persists across transactions until unlinked.
            c.begin();
            try (PgLargeObject lo = c.openLargeObject(oid, READWRITE)) {
                assertArrayEquals(payload, lo.read(payload.length));
            }
            c.unlinkLargeObject(oid);
            c.commit();
            c.begin();
            assertThrows(PgException.class, () -> c.openLargeObject(oid, READWRITE));
            c.rollback();
        }
    }

    @Test
    void seek64AndTell64TrackPositionsExactly() { // analysis-005 F4
        assumeServerAtLeast("lo_lseek64/lo_tell64", 9, 3);
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.begin();
            long oid = c.createLargeObject();
            try (PgLargeObject lo = c.openLargeObject(oid, READWRITE)) {
                lo.write(new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
                // lo_lseek64/lo_tell64 agree with their 32-bit forms in range...
                assertEquals(3L, lo.seek64(3L, 0 /* SEEK_SET */));
                assertEquals(3L, lo.tell64());
                assertEquals(3, lo.tell());
                assertArrayEquals(new byte[] {4, 5}, lo.read(2));
                // ...and address offsets past 2 GB, where the int4 form cannot (sparse: no data
                // is written there, the server just tracks the position).
                long past2Gb = 3_000_000_000L;
                assertEquals(past2Gb, lo.seek64(past2Gb, 0 /* SEEK_SET */));
                assertEquals(past2Gb, lo.tell64());
                // SEEK_END lands back at the real 8-byte end.
                assertEquals(8L, lo.seek64(0L, 2 /* SEEK_END */));
            }
            c.unlinkLargeObject(oid);
            c.commit();
        }
    }

    @Test
    void largeObjectRequiresATransaction() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // Autocommit: the descriptor dies with the implicit transaction, so reads fail clearly.
            long oid = c.createLargeObject();
            PgLargeObject lo = c.openLargeObject(oid, READWRITE);
            assertThrows(PgException.class, () -> lo.read(1));
            c.begin();
            c.unlinkLargeObject(oid);
            c.commit();
            // The connection stays usable after the failed fastpath call.
            try (PgResultStream rs = c.execute("SELECT 1")) {
                assertTrue(rs.next());
            }
        }
    }
}
