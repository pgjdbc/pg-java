package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.auth.TrustAuthenticator;
import com.jackdb.pgjava.core.transport.BackendWire;
import com.jackdb.pgjava.core.transport.MockServer;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CoreConnectionExecuteTest {

    private static PgConnectionConfig config() {
        return PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
    }

    /** Connects over a mock server whose startup is trust auth. */
    private static CoreConnection connect(MockServer server) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config(), HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config(), startup, PgConnectionListener.NO_OP);
    }

    @Test
    void selectOneWorks() {
        // Milestone M1.
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("?column?"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT 1")) {
            assertTrue(rs.next());
            assertEquals(1, rs.currentRow().getInt(1));
            assertEquals("1", rs.currentRow().getString(1));
            assertFalse(rs.next());
            assertEquals("SELECT", rs.summary().command());
        }
    }

    @Test
    void multipleRowsWithColumnsAndNulls() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("id", "name"),
                        BackendWire.dataRow("1", "alice"),
                        BackendWire.dataRow("2", null),
                        BackendWire.commandComplete("SELECT 2"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("SELECT id, name FROM t")) {
            assertEquals(2, rs.metadata().columnCount());
            assertTrue(rs.next());
            assertEquals(1, rs.currentRow().getInt(1));
            assertEquals("alice", rs.currentRow().getString("name"));
            assertTrue(rs.next());
            assertEquals(2, rs.currentRow().getInt(rs.currentRow().indexOf("id")));
            assertTrue(rs.currentRow().isNull(2));
            assertNull(rs.currentRow().getString(2));
            assertFalse(rs.next());
            assertEquals(2, rs.summary().affectedRows().orElseThrow());
        }
    }

    @Test
    void nonRowCommandHasSummaryAndNoRows() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(BackendWire.commandComplete("INSERT 0 1"), BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("INSERT INTO t VALUES (1)")) {
            assertFalse(rs.next());
            assertEquals(0, rs.metadata().columnCount());
            assertEquals("INSERT", rs.summary().command());
            assertEquals(1, rs.summary().affectedRows().orElseThrow());
        }
    }

    @Test
    void serverErrorThrowsTypedExceptionAndStaysReusable() {
        AtomicInteger calls = new AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (calls.getAndIncrement() == 0) {
                s.send(
                        BackendWire.errorResponse("ERROR", "42601", "syntax error at or near \"selct\""),
                        BackendWire.readyForQuery('I'));
            } else {
                s.send(
                        BackendWire.rowDescription("ok"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
        CoreConnection connection = connect(server);

        PgSyntaxException error = assertThrows(PgSyntaxException.class, () -> connection.execute("selct 1"));
        assertEquals("42601", error.sqlState());

        // The connection is reusable after the error.
        try (PgResultStream rs = connection.execute("SELECT 1")) {
            assertTrue(rs.next());
            assertEquals(1, rs.currentRow().getInt(1));
        }
    }

    @Test
    void connectionIsBusyUntilStreamClosed() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("c"),
                        BackendWire.dataRow("x"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        PgResultStream open = connection.execute("SELECT 1");
        assertThrows(PgException.class, () -> connection.execute("SELECT 2"));
        open.close();
        // After closing, a new query is allowed.
        try (PgResultStream rs = connection.execute("SELECT 1")) {
            assertTrue(rs.next());
        }
    }

    @Test
    void closeBeforeDrainingDiscardsRemainingRows() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("c"),
                        BackendWire.dataRow("a"),
                        BackendWire.dataRow("b"),
                        BackendWire.dataRow("c"),
                        BackendWire.commandComplete("SELECT 3"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        PgResultStream rs = connection.execute("SELECT c FROM t");
        assertTrue(rs.next());
        assertEquals("a", rs.currentRow().getString(1));
        rs.close(); // discard b, c and drain to ReadyForQuery

        try (PgResultStream again = connection.execute("SELECT c FROM t")) {
            assertTrue(again.next());
            assertEquals("a", again.currentRow().getString(1));
        }
    }
}
