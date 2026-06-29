package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgCopyInStream;
import com.jackdb.pgjava.core.PgCopyOutStream;
import com.jackdb.pgjava.core.PgResultStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Additional {@code COPY} scenarios beyond {@link CopyIT}, which already covers the text, CSV,
 * and binary round trips plus the abort/error paths (Phase 17, ADR-0003). This class focuses on
 * NEW cases: bulk loads, the {@code \N} NULL marker on both the in and out paths, custom
 * delimiters, mixed-type text rendering, and a large text round trip.
 *
 * <p>Each test runs on its own connection and uses a {@code TEMP} table, so the cases are
 * isolated without explicit cleanup.
 */
@Timeout(60)
class CopyExtendedIT extends AbstractPostgresIT {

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
    void copyInManyRows() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, val text)").close();

            int rows = 10000;
            StringBuilder payload = new StringBuilder();
            for (int i = 1; i <= rows; i++) {
                payload.append(i).append('\t').append("val-").append(i).append('\n');
            }

            try (PgCopyInStream in = connection.copyIn("COPY t FROM STDIN")) {
                in.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                assertEquals(rows, in.done(), "COPY FROM STDIN should report every row");
            }

            assertEquals(rows, count(connection, "t"));

            // sum(1..rows) = rows * (rows + 1) / 2, a cheap end-to-end integrity check.
            long expectedSum = (long) rows * (rows + 1) / 2;
            try (PgResultStream rs = connection.execute("SELECT sum(id) FROM t")) {
                assertTrue(rs.next());
                assertEquals(expectedSum, rs.currentRow().getLong(1));
            }
        }
    }

    @Test
    void copyInWithNulls() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, val text)").close();

            // The text format encodes SQL NULL as the two-character marker backslash-N.
            try (PgCopyInStream in = connection.copyIn("COPY t FROM STDIN")) {
                in.write("1\t\\N\n2\thi\n".getBytes(StandardCharsets.UTF_8));
                assertEquals(2, in.done());
            }

            try (PgResultStream rs = connection.execute("SELECT val FROM t WHERE id = 1")) {
                assertTrue(rs.next());
                assertNull(rs.currentRow().getString(1), "backslash-N should decode to SQL NULL");
            }
            try (PgResultStream rs = connection.execute("SELECT val FROM t WHERE id = 2")) {
                assertTrue(rs.next());
                assertEquals("hi", rs.currentRow().getString(1));
            }
        }
    }

    @Test
    void copyInCustomDelimiter() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, val text)").close();

            try (PgCopyInStream in =
                    connection.copyIn("COPY t FROM STDIN WITH (DELIMITER '|')")) {
                in.write("1|a\n2|b\n".getBytes(StandardCharsets.UTF_8));
                assertEquals(2, in.done());
            }

            assertEquals(2, count(connection, "t"));
            try (PgResultStream rs = connection.execute("SELECT val FROM t WHERE id = 1")) {
                assertTrue(rs.next());
                assertEquals("a", rs.currentRow().getString(1));
            }
            try (PgResultStream rs = connection.execute("SELECT val FROM t WHERE id = 2")) {
                assertTrue(rs.next());
                assertEquals("b", rs.currentRow().getString(1));
            }
        }
    }

    @Test
    void copyOutMixedTypes() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection
                    .execute("CREATE TEMP TABLE t (id int, name text, flag boolean, d date, amount numeric)")
                    .close();
            connection
                    .execute(
                            "INSERT INTO t VALUES "
                                    + "(1, 'a', true, '2021-01-01', 1.50), "
                                    + "(2, 'b', false, '2021-12-31', 2.25)")
                    .close();

            // Values are chosen so the text rendering is deterministic: booleans as t/f, dates as
            // YYYY-MM-DD, and the numeric literals printed back exactly as inserted.
            try (PgCopyOutStream out =
                    connection.copyOut("COPY (SELECT * FROM t ORDER BY id) TO STDOUT")) {
                String expected =
                        "1\ta\tt\t2021-01-01\t1.50\n" + "2\tb\tf\t2021-12-31\t2.25\n";
                assertEquals(expected, drainText(out));
            }
        }
    }

    @Test
    void copyOutWithNullPrintsBackslashN() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE t (id int, val text)").close();
            connection.execute("INSERT INTO t VALUES (1, NULL)").close();

            try (PgCopyOutStream out =
                    connection.copyOut("COPY (SELECT * FROM t ORDER BY id) TO STDOUT")) {
                String text = drainText(out);
                assertTrue(text.contains("\\N"), "the text NULL marker should be backslash-N");
            }
        }
    }

    @Test
    void roundTripLargeViaCopy() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            connection.execute("CREATE TEMP TABLE src (id int, val text)").close();
            connection.execute("CREATE TEMP TABLE dst (id int, val text)").close();
            connection
                    .execute("INSERT INTO src SELECT g, 'v' || g FROM generate_series(1, 5000) g")
                    .close();

            // Copy the rows out as text, then feed those exact bytes into an identical table.
            byte[] text;
            try (PgCopyOutStream out =
                    connection.copyOut("COPY (SELECT * FROM src ORDER BY id) TO STDOUT")) {
                text = drain(out);
            }
            try (PgCopyInStream in = connection.copyIn("COPY dst FROM STDIN")) {
                in.write(text);
                assertEquals(5000, in.done());
            }

            // A symmetric difference of zero rows means the tables are identical. Each EXCEPT is
            // parenthesized so the set-operator precedence cannot reassociate the comparison.
            try (PgResultStream rs =
                    connection.execute(
                            "SELECT count(*) FROM ("
                                    + "(SELECT * FROM src EXCEPT SELECT * FROM dst)"
                                    + " UNION ALL "
                                    + "(SELECT * FROM dst EXCEPT SELECT * FROM src)) diff")) {
                assertTrue(rs.next());
                assertEquals(0L, rs.currentRow().getLong(1), "src and dst must match exactly");
            }
        }
    }
}
