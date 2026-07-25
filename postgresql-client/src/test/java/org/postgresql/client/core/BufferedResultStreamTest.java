package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;

/**
 * The buffered (default, fetch-size 0) JDBC result path retains each row's raw column bytes and
 * decodes lazily through the same codec path as the live {@link SimpleRow}. This pins the fidelity
 * that regressed when the default path stored a decoded {@code Object[]} and served
 * {@code getString} as {@code Object.toString()} (analysis-013 F1) and eagerly decoded every column
 * at drain time so one undecodable value failed the whole query (analysis-013 F2).
 */
class BufferedResultStreamTest {

    @Test
    void getStringOfBinaryByteaIsHexLiteralNotObjectToString() {
        // Binary bytea {0xDE,0xAD} -> "\xdead"; the old default path returned "[B@<hash>".
        withBuffered(
                Oids.BYTEA,
                ProtocolConstants.FORMAT_BINARY,
                BackendWire.dataRowBinary(new byte[] {(byte) 0xDE, (byte) 0xAD}),
                buffered -> {
                    assertTrue(buffered.next());
                    assertEquals("\\xdead", buffered.currentRow().getString(1));
                });
    }

    @Test
    void getStringOfTextTimestampKeepsServerText() {
        // Text timestamp passes through verbatim; the old path decoded to LocalDateTime and returned
        // its ISO 'T' form ("2026-07-10T10:00"), dropping the seconds and diverging from pgjdbc.
        withBuffered(
                Oids.TIMESTAMP, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("2026-07-10 10:00:00"), buffered -> {
                    assertTrue(buffered.next());
                    assertEquals("2026-07-10 10:00:00", buffered.currentRow().getString(1));
                });
    }

    @Test
    void getStringOfTextBooleanIsPostgresToken() {
        // Text bool passes through as 't'; the old path decoded to Boolean and returned "true".
        withBuffered(Oids.BOOL, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("t"), buffered -> {
            assertTrue(buffered.next());
            assertEquals("t", buffered.currentRow().getString(1));
        });
    }

    @Test
    void undecodableNumericStillYieldsAReachableRow() {
        // 'NaN'::numeric has no BigDecimal representation, so the codec throws on decode. The old
        // eager drain called getObject on every column and failed the whole query here; the buffered
        // path decodes lazily, so the row is reachable and getString returns the server text.
        withBuffered(Oids.NUMERIC, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("NaN"), buffered -> {
            assertTrue(buffered.next());
            assertEquals("NaN", buffered.currentRow().getString(1));
            // Decoding to the natural type still throws -- but only when the caller asks for it.
            assertThrows(PgException.class, () -> buffered.currentRow().getObject(1));
        });
    }

    @Test
    void getStringAndGetDoubleOfBinaryNumericNaNSucceed() {
        // Binary numeric NaN (8-byte header, sign word 0xC000): the codec cannot produce a
        // BigDecimal, but getString renders the token and getDouble parses it to Double.NaN, matching
        // pgjdbc -- instead of throwing (analysis-013 F2, binary-format half).
        byte[] nan = new byte[] {0, 0, 0, 0, (byte) 0xC0, 0x00, 0, 0};
        withBufferedRows(
                Oids.NUMERIC,
                ProtocolConstants.FORMAT_BINARY,
                new byte[][] {BackendWire.dataRowBinary(nan)},
                buffered -> {
                    assertTrue(buffered.next());
                    assertEquals("NaN", buffered.currentRow().getString(1));
                    assertTrue(Double.isNaN(buffered.currentRow().getDouble(1)));
                });
    }

    @Test
    void retainedRowsAreIndependentCopies() {
        // Two rows drained from one reused wire buffer must not alias each other after detach.
        withBufferedRows(
                Oids.INT4,
                ProtocolConstants.FORMAT_TEXT,
                new byte[][] {BackendWire.dataRow("11"), BackendWire.dataRow("22")},
                buffered -> {
                    assertEquals(2, buffered.size());
                    assertTrue(buffered.next());
                    assertEquals("11", buffered.currentRow().getString(1));
                    assertTrue(buffered.next());
                    assertEquals("22", buffered.currentRow().getString(1));
                    assertFalse(buffered.next());
                    // Scroll back: the first row still decodes to its own value.
                    assertTrue(buffered.first());
                    assertEquals("11", buffered.currentRow().getString(1));
                });
    }

    private static void withBuffered(
            int typeOid, int format, byte[] dataRow, Consumer<BufferedResultStream> assertion) {
        withBufferedRows(typeOid, format, new byte[][] {dataRow}, assertion);
    }

    /** Serves the given single-column rows, drains them to a buffered stream, and runs the assertion. */
    private static void withBufferedRows(
            int typeOid, int format, byte[][] dataRows, Consumer<BufferedResultStream> assertion) {
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (f.type() != MessageType.Frontend.SYNC) {
                return;
            }
            byte[][] script = new byte[dataRows.length + 4][];
            script[0] = BackendWire.parseComplete();
            script[1] = BackendWire.bindComplete();
            script[2] = BackendWire.rowDescription1("v", typeOid, format);
            System.arraycopy(dataRows, 0, script, 3, dataRows.length);
            script[script.length - 1] = BackendWire.concat(
                    BackendWire.commandComplete("SELECT " + dataRows.length), BackendWire.readyForQuery('I'));
            s.send(script);
        });
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .preparedStatementCacheQueries(0) // unnamed path, so the column keeps the served format
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        try (CoreConnection conn =
                new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP)) {
            BufferedResultStream buffered;
            try (PgResultStream rs = conn.execute("select v", List.of())) {
                buffered = BufferedResultStream.drain(rs, conn);
            }
            assertion.accept(buffered);
        }
    }
}
