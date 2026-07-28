package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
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
 * The opt-in transient-row lifetime check (N7.3). A row is valid only until the next {@code next()}
 * (ADR-0005), and because the driver hands out one reused object per result, a caller that keeps the
 * reference and reads it later gets another row's values with no error at all. With
 * {@code -Dorg.postgresql.client.checkRowLifetime=true} that becomes a thrown
 * {@link IllegalStateException}.
 *
 * <p>The property is read into a static final at class-init, so these tests exercise
 * {@link CheckedRow} directly rather than trying to flip it mid-JVM: what needs pinning is the
 * wrapper's behavior and that {@link RowExposure} leaves the hot path alone when the flag is off.
 */
class RowLifetimeCheckTest {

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

    private static MockServer twoRowServer() {
        return new MockServer()
                .onMessage((s, f) -> s.send(
                        BackendWire.rowDescription("a"),
                        BackendWire.dataRow("1"),
                        BackendWire.dataRow("2"),
                        BackendWire.commandComplete("SELECT 2"),
                        BackendWire.readyForQuery('I')));
    }

    /** The bug the check exists for: without it, a stale row silently reports the new row's value. */
    @Test
    void withoutTheCheckAStaleRowSilentlyFollowsTheCursor() {
        org.junit.jupiter.api.Assumptions.assumeFalse(RowExposure.LIFETIME_CHECKS, "describes the flag-off default");
        CoreConnection connection = connect(twoRowServer());
        try (PgResultStream rs = connection.execute("select a")) {
            assertTrue(rs.next());
            Row stale = rs.currentRow();
            assertEquals(1, stale.getIntPrimitive(1));
            assertTrue(rs.next());
            assertEquals(2, stale.getIntPrimitive(1), "the reused row object now views the second row");
        }
    }

    @Test
    void aCheckedRowRejectsAReadAfterTheCursorAdvanced() {
        CoreConnection connection = connect(twoRowServer());
        try (PgResultStream rs = connection.execute("select a")) {
            assertTrue(rs.next());
            Row checked = new CheckedRow(RowExposure.transientRow(rs.currentRow()));
            assertEquals(1, checked.getIntPrimitive(1));

            assertTrue(rs.next());
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> checked.getIntPrimitive(1));
            assertTrue(e.getMessage().contains("read after the cursor advanced"), e.getMessage());
            assertTrue(e.getMessage().contains("handed out for row"), e.getMessage());
        }
    }

    /** Every accessor is guarded, not just the one the caller happened to try first. */
    @Test
    void everyAccessorIsGuarded() {
        CoreConnection connection = connect(twoRowServer());
        try (PgResultStream rs = connection.execute("select a")) {
            assertTrue(rs.next());
            Row checked = new CheckedRow(RowExposure.transientRow(rs.currentRow()));
            assertTrue(rs.next());

            assertThrows(IllegalStateException.class, checked::columnCount);
            assertThrows(IllegalStateException.class, () -> checked.indexOf("a"));
            assertThrows(IllegalStateException.class, () -> checked.isNull(1));
            assertThrows(IllegalStateException.class, () -> checked.getString(1));
            assertThrows(IllegalStateException.class, () -> checked.getString("a"));
            assertThrows(IllegalStateException.class, () -> checked.getBoolean(1));
            assertThrows(IllegalStateException.class, () -> checked.getInt(1));
            assertThrows(IllegalStateException.class, () -> checked.getLong(1));
            assertThrows(IllegalStateException.class, () -> checked.getDouble(1));
            assertThrows(IllegalStateException.class, () -> checked.getIntPrimitive(1));
            assertThrows(IllegalStateException.class, () -> checked.getLongPrimitive(1));
            assertThrows(IllegalStateException.class, () -> checked.getDoublePrimitive(1));
            assertThrows(IllegalStateException.class, () -> checked.getBooleanPrimitive(1));
            assertThrows(IllegalStateException.class, () -> checked.getBytes(1));
            assertThrows(IllegalStateException.class, () -> checked.getObject(1));
            assertThrows(IllegalStateException.class, () -> checked.get(1, Integer.class));
        }
    }

    /** A row read within its own lifetime passes through untouched. */
    @Test
    void aLiveRowReadsNormally() {
        CoreConnection connection = connect(twoRowServer());
        try (PgResultStream rs = connection.execute("select a")) {
            assertTrue(rs.next());
            Row checked = new CheckedRow(RowExposure.transientRow(rs.currentRow()));
            assertEquals(1, checked.columnCount());
            assertEquals(1, checked.indexOf("a"));
            assertEquals("1", checked.getString(1));
            assertEquals(1, checked.getIntPrimitive(1));

            // A fresh wrapper for the next row is live again.
            assertTrue(rs.next());
            Row second = new CheckedRow(RowExposure.transientRow(rs.currentRow()));
            assertEquals("2", second.getString(1));
        }
    }

    /** With the flag off -- the default, and how the whole suite runs -- nothing is wrapped. */
    @Test
    void theHotPathIsUnwrappedByDefault() {
        org.junit.jupiter.api.Assumptions.assumeFalse(RowExposure.LIFETIME_CHECKS, "describes the flag-off default");
        CoreConnection connection = connect(twoRowServer());
        try (PgResultStream rs = connection.execute("select a")) {
            assertTrue(rs.next());
            Row first = rs.currentRow();
            assertSame(first, rs.currentRow(), "the same transient row is handed out, not a fresh wrapper");
            assertNotSame(CheckedRow.class, first.getClass());
        }
    }
}
