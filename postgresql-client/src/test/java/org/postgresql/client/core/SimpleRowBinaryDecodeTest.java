package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.MessageType;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;

/**
 * End-to-end (via the mock server) proof that the prepared path requests binary for stable scalars
 * and decodes a binary column correctly through getObject, getInt, and getString (N3.2). No Docker.
 */
class SimpleRowBinaryDecodeTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
    }

    private static CoreConnection connect(MockServer server) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config(), HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config(), startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    /**
     * Replies to prepare()'s Sync (int4, text describe), then to executePrepared()'s Sync with binary
     * rows. The named execute skips the portal Describe (task 1), so no RowDescription is sent; the
     * client decodes using the format vector cached at prepare time (binary for int4).
     */
    private static MockServer binaryInt4Server(byte[] binaryValue) {
        AtomicInteger syncs = new AtomicInteger();
        return new MockServer().onMessage((s, f) -> {
            if (f.type() != MessageType.Frontend.SYNC) {
                return;
            }
            if (syncs.getAndIncrement() == 0) {
                s.send(
                        BackendWire.parseComplete(),
                        BackendWire.parameterDescription(),
                        BackendWire.rowDescription1("n", Oids.INT4, ProtocolConstants.FORMAT_TEXT),
                        BackendWire.readyForQuery('I'));
            } else {
                s.send(
                        BackendWire.bindComplete(),
                        BackendWire.dataRowBinary(binaryValue),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
    }

    /**
     * Prepares a single column of the given OID (text describe), then serves one scripted row on the
     * named execute. No portal Describe is sent on the execute (task 1), so {@code dataRow} must be in
     * the format the column's codec prefers (binary for stable scalars, text otherwise), which is what
     * the client decodes with.
     */
    private static MockServer columnServer(int typeOid, byte[] dataRow) {
        AtomicInteger syncs = new AtomicInteger();
        return new MockServer().onMessage((s, f) -> {
            if (f.type() != MessageType.Frontend.SYNC) {
                return;
            }
            if (syncs.getAndIncrement() == 0) {
                s.send(
                        BackendWire.parseComplete(),
                        BackendWire.parameterDescription(),
                        BackendWire.rowDescription1("c", typeOid, ProtocolConstants.FORMAT_TEXT),
                        BackendWire.readyForQuery('I'));
            } else {
                s.send(
                        BackendWire.bindComplete(),
                        dataRow,
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
    }

    /**
     * The unnamed fast path (single Sync): Parse + Bind + portal Describe + Execute in one batch, so a
     * RowDescription in {@code rowFormat} does arrive and drives decoding. Used to reach the text
     * decode path for a stable scalar (whose named-path Bind would otherwise request binary).
     */
    private static MockServer unnamedColumnServer(int typeOid, int rowFormat, byte[] dataRow) {
        return new MockServer().onMessage((s, f) -> {
            if (f.type() != MessageType.Frontend.SYNC) {
                return;
            }
            s.send(
                    BackendWire.parseComplete(),
                    BackendWire.bindComplete(),
                    BackendWire.rowDescription1("c", typeOid, rowFormat),
                    dataRow,
                    BackendWire.commandComplete("SELECT 1"),
                    BackendWire.readyForQuery('I'));
        });
    }

    /** Connects with the prepared-statement cache disabled, so every execute uses the unnamed path. */
    private static CoreConnection connectUnnamed(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .preparedStatementCacheQueries(0)
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void getByTypeUsesColumnOidNotRequestedType() { // analysis-004 F14(d)
        MockServer server = columnServer(Oids.TEXT_ARRAY, BackendWire.dataRow("{a,b,c}"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                // get(i, List.class) must decode via the text[] codec, not the first List codec (bool[]).
                assertEquals(List.of("a", "b", "c"), rs.currentRow().get(1, List.class));
            }
        }
    }

    @Test
    void getStringOnBinaryByteaReturnsHexLiteral() { // analysis-004 F14(e)
        MockServer server = columnServer(
                Oids.BYTEA, BackendWire.dataRowBinary(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                assertEquals("\\xdeadbeef", rs.currentRow().getString(1));
            }
        }
    }

    @Test
    void cachesBinaryResultFormatVectorAtPrepare() { // task 7
        MockServer server = columnServer(Oids.INT4, BackendWire.dataRow("42"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            // The vector is computed once at prepare from the described int4 column, which uses binary.
            assertArrayEquals(new int[] {ProtocolConstants.FORMAT_BINARY}, ps.resultFormatCodes());
            // Cached by reference, so every execute reuses the same array.
            assertSame(ps.resultFormatCodes(), ps.resultFormatCodes());
        }
    }

    @Test
    void cachesCompactAllTextVectorForTextColumn() { // task 7
        MockServer server = columnServer(Oids.TEXT, BackendWire.dataRow("x"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            // A text column needs no binary, so the result-format array stays empty ("all text").
            assertEquals(0, ps.resultFormatCodes().length);
        }
    }

    @Test
    void binaryInt4DecodesThroughEveryGetter() {
        try (CoreConnection conn = connect(binaryInt4Server(new byte[] {0, 0, 0, 42}))) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                assertEquals(
                        ProtocolConstants.FORMAT_BINARY, rs.metadata().column(1).format());
                Row row = rs.currentRow();
                assertEquals(42, row.getObject(1)); // getObject binary path
                assertEquals(42, row.getInt(1)); // getInt reads the binary int4 directly (task 14)
                assertEquals("42", row.getString(1)); // getString binary branch stringifies the value
            }
        }
    }

    @Test
    void binaryIntegerTypesDecodeDirectly() { // task 14
        // int2/int4/int8/oid decode straight from the payload bytes, no codec/stringify round-trip.
        assertBinaryColumn(Oids.INT2, shortBytes((short) -5), row -> {
            assertEquals(-5, row.getIntPrimitive(1));
            assertEquals(-5L, row.getLongPrimitive(1));
            assertEquals(-5, row.getInt(1));
        });
        assertBinaryColumn(Oids.INT8, longBytes(5_000_000_000L), row -> {
            assertEquals(5_000_000_000L, row.getLongPrimitive(1));
            assertEquals(5_000_000_000L, row.getLong(1));
        });
        // oid is an unsigned 32-bit value: 0xFFFFFFFF is 4294967295, not -1.
        assertBinaryColumn(Oids.OID, intBytes(-1), row -> assertEquals(4_294_967_295L, row.getLongPrimitive(1)));
    }

    @Test
    void binaryFloatTypesDecodeDirectly() { // task 14
        assertBinaryColumn(Oids.FLOAT8, doubleBytes(3.5), row -> assertEquals(3.5, row.getDoublePrimitive(1)));
        assertBinaryColumn(Oids.FLOAT4, floatBytes(3.5f), row -> assertEquals(3.5, row.getDoublePrimitive(1)));
    }

    @Test
    void binaryFastPathsRejectMismatchedWidths() { // N1.21
        // A mis-sized binary value must fail loudly; the unchecked read would otherwise return
        // bytes of the neighboring column from the shared row payload.
        assertBinaryColumn(Oids.INT4, new byte[] {0, 0, 42}, row -> {
            PgException e = assertThrows(PgException.class, () -> row.getIntPrimitive(1));
            assertTrue(e.getMessage().contains("expected 4"), e.getMessage());
        });
        assertBinaryColumn(
                Oids.INT8,
                new byte[] {0, 0, 0, 42},
                row -> assertThrows(PgException.class, () -> row.getLongPrimitive(1)));
        assertBinaryColumn(
                Oids.FLOAT8,
                new byte[] {0, 0, 0, 0},
                row -> assertThrows(PgException.class, () -> row.getDoublePrimitive(1)));
        // A zero-length bool read the byte after the column, or past the end of a buffered row.
        assertBinaryColumn(
                Oids.BOOL, new byte[0], row -> assertThrows(PgException.class, () -> row.getBooleanPrimitive(1)));
        assertBinaryColumn(Oids.BOOL, new byte[] {1}, row -> assertTrue(row.getBooleanPrimitive(1)));
    }

    @Test
    void binaryInt8OverflowingIntThrowsWithTheValue() { // task 14
        assertBinaryColumn(Oids.INT8, longBytes(5_000_000_000L), row -> {
            PgException e = assertThrows(PgException.class, () -> row.getInt(1));
            assertEquals("cannot convert column 1 to int: 5000000000", e.getMessage());
            // The same value fits in a long, so getLong must not overflow.
            assertEquals(5_000_000_000L, row.getLong(1));
        });
    }

    /** Runs {@code assertion} over one binary column of the given OID served on the named path. */
    private static void assertBinaryColumn(int typeOid, byte[] binary, java.util.function.Consumer<Row> assertion) {
        try (CoreConnection conn = connect(columnServer(typeOid, BackendWire.dataRowBinary(binary)))) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                assertEquals(
                        ProtocolConstants.FORMAT_BINARY, rs.metadata().column(1).format());
                assertion.accept(rs.currentRow());
            }
        }
    }

    private static byte[] shortBytes(short v) {
        return java.nio.ByteBuffer.allocate(2).putShort(v).array();
    }

    private static byte[] intBytes(int v) {
        return java.nio.ByteBuffer.allocate(4).putInt(v).array();
    }

    private static byte[] longBytes(long v) {
        return java.nio.ByteBuffer.allocate(8).putLong(v).array();
    }

    private static byte[] floatBytes(float v) {
        return java.nio.ByteBuffer.allocate(4).putFloat(v).array();
    }

    private static byte[] doubleBytes(double v) {
        return java.nio.ByteBuffer.allocate(8).putDouble(v).array();
    }

    @Test
    void textIntDecodesDirectlyFromByteSliceAcrossEdgeCases() { // misc-improvements Finding 3
        record Case(String wire, int expected) {}
        for (Case c : new Case[] {
            new Case("42", 42),
            new Case("-42", -42),
            new Case("+42", 42), // leading '+', matches Integer.valueOf
            new Case("  17  ", 17), // leading/trailing whitespace, matches value.trim()
            new Case("2147483647", Integer.MAX_VALUE),
            new Case("-2147483648", Integer.MIN_VALUE),
            new Case("0", 0)
        }) {
            // Text int4 is only reachable on the unnamed path: the named path would request binary for
            // an int4 column, so the text decode path is exercised through the unnamed fast path here.
            MockServer server =
                    unnamedColumnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow(c.wire()));
            try (CoreConnection conn = connectUnnamed(server)) {
                try (PgResultStream rs = conn.execute("select 1", List.of())) {
                    assertTrue(rs.next());
                    Row row = rs.currentRow();
                    assertEquals(c.expected(), row.getInt(1), c.wire());
                    assertEquals((long) c.expected(), row.getLong(1), c.wire());
                }
            }
        }
    }

    @Test
    void textIntOverflowThrowsPgExceptionWithColumnMessage() { // misc-improvements Finding 3
        MockServer server =
                unnamedColumnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("99999999999"));
        try (CoreConnection conn = connectUnnamed(server)) {
            try (PgResultStream rs = conn.execute("select 1", List.of())) {
                assertTrue(rs.next());
                Row row = rs.currentRow();
                PgException e = assertThrows(PgException.class, () -> row.getInt(1));
                assertEquals("cannot convert column 1 to int: 99999999999", e.getMessage());
                // The same value fits in a long, so getLong must not overflow.
                assertEquals(99999999999L, row.getLong(1));
            }
        }
    }

    @Test
    void textNullIntColumnReturnsNull() { // misc-improvements Finding 3
        MockServer server =
                unnamedColumnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow((String) null));
        try (CoreConnection conn = connectUnnamed(server)) {
            try (PgResultStream rs = conn.execute("select 1", List.of())) {
                assertTrue(rs.next());
                Row row = rs.currentRow();
                assertNull(row.getInt(1));
                assertNull(row.getLong(1));
            }
        }
    }

    @Test
    void binaryNullColumnStaysNull() {
        try (CoreConnection conn = connect(binaryInt4Server(null))) {
            CorePreparedStatement ps = (CorePreparedStatement) conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                Row row = rs.currentRow();
                assertNull(row.getObject(1));
                assertNull(row.getInt(1));
                assertNull(row.getString(1));
            }
        }
    }
}
