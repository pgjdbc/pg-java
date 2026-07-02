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
        return connect(server, config());
    }

    /** Connects over a mock server with a specific configuration (e.g. custom size limits). */
    private static CoreConnection connect(MockServer server, PgConnectionConfig config) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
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
    void multiStatementTrailingErrorThrowsAtExecute() {
        // analysis-004 F1: "INSERT a; INSERT b" where b fails -- the first CommandComplete ends the
        // result during priming, and the trailing ErrorResponse must surface, not be drained away.
        AtomicInteger calls = new AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (calls.getAndIncrement() == 0) {
                s.send(
                        BackendWire.commandComplete("INSERT 0 1"),
                        BackendWire.errorResponse("ERROR", "23505", "duplicate key value violates unique constraint"),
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

        PgIntegrityConstraintException error = assertThrows(
                PgIntegrityConstraintException.class,
                () -> connection.execute("INSERT INTO t VALUES (1); INSERT INTO t VALUES (1)"));
        assertEquals("23505", error.sqlState());

        // The connection is reusable after the error (drained to ReadyForQuery, not broken).
        try (PgResultStream rs = connection.execute("SELECT 1")) {
            assertTrue(rs.next());
            assertEquals(1, rs.currentRow().getInt(1));
        }
    }

    @Test
    void rowResultTrailingErrorThrowsFromFinalNext() {
        // analysis-004 F1: "SELECT ...; bad" -- rows arrive, then CommandComplete, then the trailing
        // statement's ErrorResponse. The final next() must throw instead of reporting success.
        AtomicInteger calls = new AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (calls.getAndIncrement() == 0) {
                s.send(
                        BackendWire.rowDescription("c"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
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

        PgResultStream rs = connection.execute("SELECT 1; selct 2");
        assertTrue(rs.next());
        assertEquals("1", rs.currentRow().getString(1));
        PgSyntaxException error = assertThrows(PgSyntaxException.class, rs::next);
        assertEquals("42601", error.sqlState());
        rs.close(); // second close is a no-op and must not rethrow

        try (PgResultStream again = connection.execute("SELECT 1")) {
            assertTrue(again.next());
        }
    }

    @Test
    void earlyCloseSurfacesTrailingError() {
        // analysis-004 F1: closing before consuming the result must still surface a trailing error
        // seen while draining, instead of discarding it silently.
        AtomicInteger calls = new AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (calls.getAndIncrement() == 0) {
                s.send(
                        BackendWire.rowDescription("c"),
                        BackendWire.dataRow("a"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.errorResponse("ERROR", "23505", "duplicate key value violates unique constraint"),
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

        PgResultStream rs = connection.execute("SELECT c FROM t; INSERT INTO t VALUES (1)");
        assertTrue(rs.next());
        assertEquals("a", rs.currentRow().getString(1));
        PgIntegrityConstraintException error = assertThrows(PgIntegrityConstraintException.class, rs::close);
        assertEquals("23505", error.sqlState());
        rs.close(); // idempotent: no second throw

        try (PgResultStream again = connection.execute("SELECT 1")) {
            assertTrue(again.next());
        }
    }

    @Test
    void oversizedValueFailsFastAndStaysUsable() {
        // ADR-0008 / analysis-004 F4: the opt-in per-value cap is enforced on the DataRow path.
        AtomicInteger calls = new AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (calls.getAndIncrement() == 0) {
                s.send(
                        BackendWire.rowDescription("c"),
                        BackendWire.dataRow("hello"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            } else {
                s.send(
                        BackendWire.rowDescription("ok"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .sizeLimits(new SizeLimits(SizeLimits.UNLIMITED, 4))
                .build();
        CoreConnection connection = connect(server, config);

        PgResultStream rs = connection.execute("SELECT c FROM t");
        PgException error = assertThrows(PgException.class, rs::next);
        assertTrue(error.getMessage().contains("maxSingleValueLength"));

        // The violating result was drained; the connection is released and reusable.
        try (PgResultStream again = connection.execute("SELECT 1")) {
            assertTrue(again.next());
            assertEquals(1, again.currentRow().getInt(1));
        }
    }

    @Test
    void valueAtCapAndNullColumnsPassUnderValueLimit() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a", "b"),
                        BackendWire.dataRow("hello", null),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .sizeLimits(new SizeLimits(SizeLimits.UNLIMITED, 5))
                .build();
        CoreConnection connection = connect(server, config);

        try (PgResultStream rs = connection.execute("SELECT a, b FROM t")) {
            assertTrue(rs.next());
            assertEquals("hello", rs.currentRow().getString(1));
            assertTrue(rs.currentRow().isNull(2));
            assertFalse(rs.next());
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
