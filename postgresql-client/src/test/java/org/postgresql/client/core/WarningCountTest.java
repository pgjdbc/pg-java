package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;

/**
 * {@code warningCount()} is the size of the notice chain read without building it (R7). The JDBC
 * layer marks a position in the chain on every execute; doing that by copying a
 * {@code ConcurrentLinkedQueue} made each execute cost O(notices), and a chatty {@code RAISE
 * NOTICE} function grows the queue without bound, so the cost compounded across a session.
 */
class WarningCountTest {

    /** Answers each simple query with {@code notices} NoticeResponses and an empty command tag. */
    private static CoreConnection connect(int notices) {
        MockServer server = new MockServer();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')))
                .onMessage((s, frame) -> {
                    if ((char) frame.type() != 'Q') {
                        return;
                    }
                    for (int i = 0; i < notices; i++) {
                        s.send(BackendWire.noticeResponse("notice " + i));
                    }
                    s.send(BackendWire.commandComplete("SET"), BackendWire.readyForQuery('I'));
                });
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static void run(CoreConnection connection) {
        try (PgResultStream rs = connection.execute("select 1")) {
            while (rs.next()) {
                // drain
            }
        }
    }

    @Test
    void countTracksTheChainAndTheClear() {
        try (CoreConnection connection = connect(3)) {
            assertEquals(0, connection.warningCount());

            run(connection);
            assertEquals(3, connection.warningCount());
            assertEquals(connection.warnings().size(), connection.warningCount());

            run(connection);
            assertEquals(6, connection.warningCount());
            assertEquals(connection.warnings().size(), connection.warningCount());

            connection.clearWarnings();
            assertEquals(0, connection.warningCount());
            assertEquals(connection.warnings().size(), connection.warningCount());

            run(connection);
            assertEquals(3, connection.warningCount());
        }
    }

    @Test
    void aNoticeStormIsCountedWithoutWalkingTheChain() {
        // The shape that made this expensive: a chatty function raising thousands of notices, then
        // execute after execute each marking its position in the chain. The count is maintained on
        // append, so marking a position never walks the queue however long it has grown.
        try (CoreConnection connection = connect(5_000)) {
            run(connection);
            assertEquals(5_000, connection.warningCount());
            for (int i = 0; i < 10; i++) {
                int base = connection.warningCount();
                run(connection);
                assertEquals(base + 5_000, connection.warningCount());
            }
            assertEquals(connection.warnings().size(), connection.warningCount());
        }
    }
}
