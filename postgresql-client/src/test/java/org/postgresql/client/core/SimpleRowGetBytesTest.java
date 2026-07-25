package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
 * Regression: {@link SimpleRow#getBytes} must decode a bytea column through its codec, not return
 * the raw wire slice. A text-format bytea arrives as the {@code \x...} hex literal, so the raw slice
 * is that literal text (double the length, wrong bytes) rather than the value. This corrupted every
 * bytea read through {@code getBytes}/{@code getBinaryStream} -- notably an ORM's Java-serialization
 * storage, whose {@code ObjectInputStream} then failed with StreamCorrupted/ClassNotFound.
 *
 * <p>getBytes is also restricted to bytea (JDBC's binary type): core rejects any other type rather
 * than returning undefined bytes; the pgjdbc-compatible fallback for other types lives in PgResultSet.
 */
class SimpleRowGetBytesTest {

    @Test
    void getBytesDecodesTextFormatBytea() {
        // The server sends bytea in text format as the hex literal for {0xDE,0xAD,0xBE,0xEF}.
        withColumn(
                Oids.BYTEA,
                BackendWire.dataRow("\\xdeadbeef"),
                row -> assertArrayEquals(
                        new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF},
                        row.getBytes(1),
                        "getBytes must decode the \\x hex literal, not return it verbatim"));
    }

    @Test
    void getBytesDecodesEmptyBytea() {
        withColumn(Oids.BYTEA, BackendWire.dataRow("\\x"), row -> assertArrayEquals(new byte[0], row.getBytes(1)));
    }

    @Test
    void getBytesReturnsNullForSqlNullBytea() {
        withColumn(Oids.BYTEA, BackendWire.dataRow((String) null), row -> assertNull(row.getBytes(1)));
    }

    @Test
    void getBytesRejectsNonByteaColumn() {
        // A non-bytea column: core getBytes is bytea-only, so it throws rather than returning the
        // raw text bytes. (The JDBC layer provides the lenient text-as-bytes fallback.)
        withColumn(
                Oids.INT4, BackendWire.dataRow("1234"), row -> assertThrows(PgException.class, () -> row.getBytes(1)));
    }

    /** Serves one single-column text-format row of the given type over the unnamed path. */
    private static void withColumn(int typeOid, byte[] dataRow, Consumer<Row> assertion) {
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (f.type() != MessageType.Frontend.SYNC) {
                return;
            }
            s.send(
                    BackendWire.parseComplete(),
                    BackendWire.bindComplete(),
                    BackendWire.rowDescription1("v", typeOid, ProtocolConstants.FORMAT_TEXT),
                    dataRow,
                    BackendWire.commandComplete("SELECT 1"),
                    BackendWire.readyForQuery('I'));
        });
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .preparedStatementCacheQueries(0) // unnamed path, so the column stays text
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        try (CoreConnection conn =
                new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP)) {
            try (PgResultStream rs = conn.execute("select v", List.of())) {
                assertTrue(rs.next());
                assertion.accept(rs.currentRow());
            }
        }
    }
}
