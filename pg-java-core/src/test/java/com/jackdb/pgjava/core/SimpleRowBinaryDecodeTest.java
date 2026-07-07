package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.auth.TrustAuthenticator;
import com.jackdb.pgjava.core.transport.BackendWire;
import com.jackdb.pgjava.core.transport.MockServer;
import com.jackdb.pgjava.protocol.MessageType;
import com.jackdb.pgjava.protocol.Oids;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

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

    /** Replies to prepare()'s Sync (int4, text describe), then to executePrepared()'s Sync with binary rows. */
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
                        BackendWire.rowDescription1("n", Oids.INT4, ProtocolConstants.FORMAT_BINARY),
                        BackendWire.dataRowBinary(binaryValue),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
    }

    /** Prepares a single column of the given OID (text describe), then serves one scripted row. */
    private static MockServer columnServer(int typeOid, int rowFormat, byte[] dataRow) {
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
                        BackendWire.rowDescription1("c", typeOid, rowFormat),
                        dataRow,
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
    }

    @Test
    void getByTypeUsesColumnOidNotRequestedType() { // analysis-004 F14(d)
        MockServer server =
                columnServer(Oids.TEXT_ARRAY, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("{a,b,c}"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                // get(i, List.class) must decode via the text[] codec, not the first List codec (bool[]).
                assertEquals(List.of("a", "b", "c"), rs.currentRow().get(1, List.class));
            }
        }
    }

    @Test
    void getStringOnBinaryByteaReturnsHexLiteral() { // analysis-004 F14(e)
        MockServer server =
                columnServer(Oids.BYTEA, ProtocolConstants.FORMAT_BINARY, BackendWire.dataRowBinary(new byte[] {
                    (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF
                }));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                assertEquals("\\xdeadbeef", rs.currentRow().getString(1));
            }
        }
    }

    @Test
    void cachesBinaryResultFormatVectorAtPrepare() { // task 7
        MockServer server = columnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("42"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = conn.prepare("select 1");
            // The vector is computed once at prepare from the described int4 column, which uses binary.
            assertArrayEquals(new int[] {ProtocolConstants.FORMAT_BINARY}, ps.resultFormatCodes());
            // Cached by reference, so every execute reuses the same array.
            assertSame(ps.resultFormatCodes(), ps.resultFormatCodes());
        }
    }

    @Test
    void cachesCompactAllTextVectorForTextColumn() { // task 7
        MockServer server = columnServer(Oids.TEXT, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("x"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = conn.prepare("select 1");
            // A text column needs no binary, so the result-format array stays empty ("all text").
            assertEquals(0, ps.resultFormatCodes().length);
        }
    }

    @Test
    void binaryInt4DecodesThroughEveryGetter() {
        try (CoreConnection conn = connect(binaryInt4Server(new byte[] {0, 0, 0, 42}))) {
            CorePreparedStatement ps = conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
                assertTrue(rs.next());
                assertEquals(
                        ProtocolConstants.FORMAT_BINARY, rs.metadata().column(1).format());
                Row row = rs.currentRow();
                assertEquals(42, row.getObject(1)); // getObject binary path
                assertEquals(42, row.getInt(1)); // getInt routes through the binary getString branch
                assertEquals("42", row.getString(1)); // getString binary branch stringifies the value
            }
        }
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
            MockServer server = columnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow(c.wire()));
            try (CoreConnection conn = connect(server)) {
                CorePreparedStatement ps = conn.prepare("select 1");
                try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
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
        MockServer server = columnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow("99999999999"));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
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
        MockServer server = columnServer(Oids.INT4, ProtocolConstants.FORMAT_TEXT, BackendWire.dataRow((String) null));
        try (CoreConnection conn = connect(server)) {
            CorePreparedStatement ps = conn.prepare("select 1");
            try (PgResultStream rs = conn.executePrepared(ps, List.of(), 0)) {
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
            CorePreparedStatement ps = conn.prepare("select 1");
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
