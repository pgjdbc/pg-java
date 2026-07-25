package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgCopyInStream;
import org.postgresql.client.core.PgCopyOutStream;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises the {@code COPY} protocol against a real PostgreSQL: {@code FROM STDIN}
 * ({@link PgCopyInStream}) and {@code TO STDOUT} ({@link PgCopyOutStream}) across the text,
 * CSV, and binary formats, plus the abort/error paths (Phase 17, ADR-0003).
 *
 * <p>Each test runs on its own connection and uses a {@code TEMP} table, so the cases are
 * isolated without explicit cleanup.
 */
@Timeout(60)
class CopyIT extends AbstractPostgresIT {

    /** Reads a COPY-out stream to completion and returns the concatenated raw bytes. */
    private static byte[] drain(PgCopyOutStream out) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk;
        while ((chunk = out.readChunk()) != null) {
            buffer.writeBytes(chunk);
        }
        return buffer.toByteArray();
    }

    private static String drainText(PgCopyOutStream out) {
        return new String(drain(out), StandardCharsets.UTF_8);
    }

    private static long count(CoreConnection connection, String table) {
        try (PgResultStream rs = connection.execute("SELECT count(*) FROM " + table)) {
            assertTrue(rs.next());
            return rs.currentRow().getLong(1);
        }
    }

    @Test
    void copyInThenOutTextFormat() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, name text)").close();

            try (PgCopyInStream in = connection.copyIn("COPY t FROM STDIN")) {
                in.write("1\talice\n2\tbob\n".getBytes(StandardCharsets.UTF_8));
                assertEquals(2, in.done(), "COPY FROM STDIN should report two rows");
            }

            // ORDER BY makes the TO STDOUT output deterministic regardless of heap order.
            try (PgCopyOutStream out = connection.copyOut("COPY (SELECT * FROM t ORDER BY id) TO STDOUT")) {
                assertEquals("1\talice\n2\tbob\n", drainText(out));
                assertEquals(2, out.handledRowCount(), "COPY TO STDOUT should report two rows");
            }
        }
    }

    @Test
    void copyInCsvFormat() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, name text)").close();

            try (PgCopyInStream in = connection.copyIn("COPY t FROM STDIN WITH (FORMAT csv)")) {
                in.write("3,carol\n4,dave\n".getBytes(StandardCharsets.UTF_8));
                assertEquals(2, in.done());
            }
            assertEquals(2, count(connection, "t"));
        }
    }

    @Test
    void copyOutCsvWithHeader() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, name text)").close();
            connection.execute("INSERT INTO t VALUES (1, 'alice'), (2, 'bob')").close();

            try (PgCopyOutStream out =
                    connection.copyOut("COPY (SELECT * FROM t ORDER BY id) TO STDOUT WITH (FORMAT csv, HEADER true)")) {
                assertEquals("id,name\n1,alice\n2,bob\n", drainText(out));
            }
        }
    }

    @Test
    void copyBinaryRoundTrips() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection
                    .execute("CREATE TEMP TABLE src (id int, name text, flag boolean)")
                    .close();
            connection
                    .execute("CREATE TEMP TABLE dst (id int, name text, flag boolean)")
                    .close();
            connection
                    .execute("INSERT INTO src VALUES (1, 'alice', true), (2, 'bob', false)")
                    .close();

            // Copy out in binary, then feed those exact bytes back in: a pure protocol round trip
            // that never parses the binary payload itself.
            byte[] binary;
            try (PgCopyOutStream out = connection.copyOut("COPY src TO STDOUT WITH (FORMAT binary)")) {
                binary = drain(out);
            }
            try (PgCopyInStream in = connection.copyIn("COPY dst FROM STDIN WITH (FORMAT binary)")) {
                in.write(binary);
                assertEquals(2, in.done());
            }

            try (PgResultStream rs =
                    connection.execute("SELECT count(*) FROM src s JOIN dst d USING (id, name, flag)")) {
                assertTrue(rs.next());
                assertEquals(2L, rs.currentRow().getLong(1), "every src row should round-trip into dst");
            }
        }
    }

    @Test
    void copyInFailAbortsWithoutInserting() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int)").close();

            PgCopyInStream in = connection.copyIn("COPY t FROM STDIN");
            in.write("1\n".getBytes(StandardCharsets.UTF_8));
            // CopyFail raises a server error by design; the whole COPY is rolled back.
            assertThrows(PgException.class, () -> in.fail("client aborted the copy"));

            assertEquals(0, count(connection, "t"), "a failed COPY must insert nothing");
        }
    }

    @Test
    void copyOutServerErrorDuringCloseDrainLeavesConnectionUsable() { // analysis-005 F7
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            // The division fails mid-stream (row 500), well after the CopyOutResponse primes.
            PgCopyOutStream out =
                    connection.copyOut("COPY (SELECT 1/(500-i) FROM generate_series(1, 1000) i) TO STDOUT");
            // Abandon the copy without reading: the discard drain in close() hits the server's
            // ErrorResponse, which syncs to ReadyForQuery -- the connection must stay usable.
            out.close();
            assertFalse(connection.isBroken(), "a synced close-drain error must not cost the connection");
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void copyInMalformedDataRaisesAndConnectionRecovers() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int)").close();

            PgCopyInStream in = connection.copyIn("COPY t FROM STDIN");
            in.write("not-an-integer\n".getBytes(StandardCharsets.UTF_8));
            assertThrows(PgException.class, in::done, "an invalid integer should fail the COPY");

            // The connection must drain back to a usable state after the COPY error.
            assertEquals(0, count(connection, "t"));
        }
    }
}
