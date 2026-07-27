package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * Pins {@link PgResultStream#nextResult()} for the simple query protocol (N3.8): one {@code Query}
 * runs every statement in the string, so a cycle can carry several results and the stream walks
 * them. The mock server scripts the exact message sequence a real server sends, which is what makes
 * the interesting cases -- a row-less result between two row results, an error in a later statement,
 * abandoning a result half-read -- testable without a server.
 */
class MultipleResultsTest {

    private static CoreConnection connect(MockServer server) {
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    /** {@code select 1; select 2}: two row results in one cycle. */
    @Test
    void walksTwoRowResults() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.rowDescription("b"),
                        BackendWire.dataRow("2"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("select 1 as a; select 2 as b")) {
            assertEquals("a", rs.metadata().column(1).name());
            assertTrue(rs.next());
            assertEquals(1, rs.currentRow().getInt(1));
            assertFalse(rs.next());

            assertTrue(rs.nextResult());
            assertEquals("b", rs.metadata().column(1).name());
            assertTrue(rs.next());
            assertEquals(2, rs.currentRow().getInt(1));
            assertFalse(rs.next());

            assertFalse(rs.nextResult());
        }
    }

    /** A single-statement query has exactly one result, so nextResult never finds another. */
    @Test
    void singleResultReportsNoMore() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("select 1 as a")) {
            assertTrue(rs.next());
            assertFalse(rs.next());
            assertFalse(rs.nextResult());
        }
    }

    /** The extended protocol's Execute yields one result, so its stream never reads ahead. */
    @Test
    void extendedProtocolReportsNoMore() {
        MockServer server = new MockServer().onMessage((s, f) -> {
            if ((char) f.type() == 'S') {
                s.send(
                        BackendWire.parseComplete(),
                        BackendWire.bindComplete(),
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("select $1 as a", java.util.List.of(1))) {
            assertTrue(rs.next());
            assertFalse(rs.nextResult());
        }
    }

    /** nextResult from a half-read result discards the rest of it, the way close() does. */
    @Test
    void abandoningARowResultMovesOn() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.dataRow("2"),
                        BackendWire.dataRow("3"),
                        BackendWire.commandComplete("SELECT 3"),
                        BackendWire.rowDescription("b"),
                        BackendWire.dataRow("9"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("select a; select b")) {
            assertTrue(rs.next());
            assertEquals(1, rs.currentRow().getInt(1));
            assertTrue(rs.nextResult());
            assertTrue(rs.next());
            assertEquals(9, rs.currentRow().getInt(1));
            assertFalse(rs.nextResult());
        }
    }

    /**
     * A command in the middle: {@code select 1; update t set c = 1; select 2}. The row-less result
     * carries its tag and no columns, and the third result still arrives -- the stream must read
     * ahead again after adopting a result that was already over.
     */
    @Test
    void walksACommandResultBetweenTwoRowResults() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.commandComplete("UPDATE 4"),
                        BackendWire.rowDescription("b"),
                        BackendWire.dataRow("2"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("select 1 as a; update t set c = 1; select 2 as b")) {
            assertTrue(rs.next());
            assertFalse(rs.next());

            assertTrue(rs.nextResult());
            assertEquals(0, rs.metadata().columnCount());
            assertEquals("UPDATE", rs.summary().command());
            assertEquals(4L, rs.summary().affectedRows().getAsLong());
            assertFalse(rs.next());

            assertTrue(rs.nextResult());
            assertEquals("b", rs.metadata().column(1).name());
            assertTrue(rs.next());
            assertEquals(2, rs.currentRow().getInt(1));
            assertFalse(rs.nextResult());
        }
    }

    /** A leading command result: the whole cycle can be commands. */
    @Test
    void walksTwoCommandResults() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.commandComplete("INSERT 0 2"),
                        BackendWire.commandComplete("DELETE 3"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("insert into t values (1),(2); delete from u")) {
            assertEquals("INSERT", rs.summary().command());
            assertEquals(2L, rs.summary().affectedRows().getAsLong());
            assertTrue(rs.nextResult());
            assertEquals("DELETE", rs.summary().command());
            assertEquals(3L, rs.summary().affectedRows().getAsLong());
            assertFalse(rs.nextResult());
        }
    }

    /**
     * A later statement failing: the first result stays readable and the error surfaces once the
     * cycle has finished cleanly, rather than as a broken connection (analysis-004 F1). Reading past
     * the first result's end is what reaches the error, so it is thrown there rather than from
     * {@code nextResult()} -- unchanged by N3.8, since a failing statement produces no result to
     * move on to.
     */
    @Test
    void aLaterStatementsErrorSurfacesAtTheEnd() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.errorResponse("ERROR", "42P01", "relation \"nope\" does not exist"),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        PgResultStream rs = connection.execute("select 1 as a; select * from nope");
        assertTrue(rs.next());
        PgException error = assertThrows(PgException.class, rs::next);
        assertEquals("42P01", error.sqlState());
        assertFalse(rs.nextResult());
        assertFalse(connection.isBroken());
    }

    /**
     * A message that is not the head of a walkable result -- a COPY from a later statement of the
     * string -- ends the cycle by draining, not by declaring the connection broken.
     */
    @Test
    void aTrailingCopyEndsTheCycleCleanly() {
        MockServer server = new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.copyInResponse(1),
                        BackendWire.readyForQuery('I')));
        CoreConnection connection = connect(server);

        try (PgResultStream rs = connection.execute("select 1 as a; copy t from stdin")) {
            assertTrue(rs.next());
            assertFalse(rs.next());
            assertFalse(rs.nextResult());
        }
        assertFalse(connection.isBroken());
    }

    /**
     * Closing part-way through drains every remaining result, so the connection is idle and usable;
     * a closed stream then reports no further results rather than reading off a released connection.
     */
    @Test
    void closingMidCycleDrainsTheRest() {
        java.util.concurrent.atomic.AtomicInteger queries = new java.util.concurrent.atomic.AtomicInteger();
        MockServer server = new MockServer().onMessage((s, f) -> {
            if (queries.getAndIncrement() == 0) {
                s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.rowDescription("b"),
                        BackendWire.dataRow("2"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            } else {
                s.send(
                        BackendWire.rowDescription("c"),
                        BackendWire.dataRow("7"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
        CoreConnection connection = connect(server);

        PgResultStream first = connection.execute("select 1 as a; select 2 as b");
        assertTrue(first.next());
        first.close();
        assertFalse(first.nextResult());

        try (PgResultStream rs = connection.execute("select 7 as c")) {
            assertTrue(rs.next());
            assertEquals(7, rs.currentRow().getInt(1));
        }
    }
}
