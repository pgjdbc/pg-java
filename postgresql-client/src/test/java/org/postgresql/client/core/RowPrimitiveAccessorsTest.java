package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;

/**
 * Task 11: the primitive row accessors decode a text column without boxing, returning 0/false for
 * SQL NULL (paired with isNull), while the boxed getters keep returning null for NULL.
 */
class RowPrimitiveAccessorsTest {

    /** Serves one single-column text row over the unnamed path so the served format is exactly text. */
    private static void withTextColumn(int typeOid, byte[] dataRow, Consumer<Row> assertion) {
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (f.type() != org.postgresql.client.protocol.MessageType.Frontend.SYNC) {
                return;
            }
            s.send(
                    BackendWire.parseComplete(),
                    BackendWire.bindComplete(),
                    BackendWire.rowDescription1("c", typeOid, ProtocolConstants.FORMAT_TEXT),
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
            try (PgResultStream rs = conn.execute("select 1", List.of())) {
                assertTrue(rs.next());
                assertion.accept(rs.currentRow());
            }
        }
    }

    @Test
    void intPrimitivesReturnValueAndBoxedGettersAgree() {
        withTextColumn(Oids.INT4, BackendWire.dataRow("42"), row -> {
            assertEquals(42, row.getIntPrimitive(1));
            assertEquals(42L, row.getLongPrimitive(1));
            assertEquals(42, row.getInt(1));
            assertFalse(row.isNull(1));
        });
    }

    @Test
    void nullIntPrimitivesReturnZeroButBoxedGettersReturnNull() {
        withTextColumn(Oids.INT4, BackendWire.dataRow((String) null), row -> {
            assertTrue(row.isNull(1));
            assertEquals(0, row.getIntPrimitive(1));
            assertEquals(0L, row.getLongPrimitive(1));
            assertNull(row.getInt(1));
            assertNull(row.getLong(1));
        });
    }

    @Test
    void doublePrimitiveReturnsValueAndNullReturnsZero() {
        withTextColumn(Oids.FLOAT8, BackendWire.dataRow("3.5"), row -> assertEquals(3.5, row.getDoublePrimitive(1)));
        withTextColumn(Oids.FLOAT8, BackendWire.dataRow((String) null), row -> {
            assertEquals(0d, row.getDoublePrimitive(1));
            assertNull(row.getDouble(1));
        });
    }

    @Test
    void booleanPrimitiveDecodesCanonicalBytesWithoutAString() {
        withTextColumn(Oids.BOOL, BackendWire.dataRow("t"), row -> assertTrue(row.getBooleanPrimitive(1)));
        withTextColumn(Oids.BOOL, BackendWire.dataRow("f"), row -> assertFalse(row.getBooleanPrimitive(1)));
        withTextColumn(Oids.BOOL, BackendWire.dataRow((String) null), row -> {
            assertFalse(row.getBooleanPrimitive(1));
            assertNull(row.getBoolean(1));
        });
    }
}
