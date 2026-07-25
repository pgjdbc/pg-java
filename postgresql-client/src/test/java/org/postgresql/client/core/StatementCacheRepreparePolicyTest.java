package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.protocol.framing.Frame;

/**
 * The 0A000 ("cached plan must not change result type") re-prepare must not retry inside a
 * transaction the error just aborted: re-executing there fails 25P02 and masks the real 0A000
 * cause (analysis-013 A12-M9). When the post-error transaction status is FAILED, the original
 * 0A000 must surface unchanged and the driver must not re-Parse.
 */
@Timeout(15)
class StatementCacheRepreparePolicyTest {

    @Test
    void doesNotRetryReprepareInsideAFailedTransaction() {
        AtomicInteger parseCount = new AtomicInteger();
        MockServer.Reaction script = new MockServer.Reaction() {
            private boolean sawParse;
            private boolean sawBind;

            @Override
            public void react(MockServer server, Frame frame) {
                switch ((char) frame.type()) {
                    case 'P' -> {
                        parseCount.incrementAndGet();
                        sawParse = true;
                    }
                    case 'B' -> sawBind = true;
                    case 'S' -> {
                        if (sawParse && !sawBind) {
                            // prepare(): Parse + Describe.statement + Sync
                            server.send(
                                    BackendWire.parseComplete(),
                                    BackendWire.parameterDescription(),
                                    BackendWire.rowDescription("c"),
                                    BackendWire.readyForQuery('I'));
                        } else if (sawBind) {
                            // execute: the cached plan is invalid -> 0A000, and the enclosing
                            // transaction is now FAILED (ReadyForQuery reports 'E').
                            server.send(
                                    BackendWire.bindComplete(),
                                    BackendWire.errorResponse(
                                            "ERROR", "0A000", "cached plan must not change result type"),
                                    BackendWire.readyForQuery('E'));
                        }
                        sawParse = false;
                        sawBind = false;
                    }
                    default -> {
                        /* Describe/Execute answered on Sync */
                    }
                }
            }
        };
        CoreConnection connection = connect(new MockServer().onMessage(script));

        PgException error = assertThrows(
                PgException.class,
                () -> connection.execute("SELECT $1", List.of(1)).close());
        assertEquals("0A000", error.sqlState(), "the original 0A000 must surface, not a masking 25P02");
        assertEquals(1, parseCount.get(), "must not re-Parse inside the failed transaction");
    }

    @Test
    void retriesOnceOn26000InAutocommit() { // N1.21
        AtomicInteger parseCount = new AtomicInteger();
        AtomicInteger executeCount = new AtomicInteger();
        MockServer.Reaction script = new MockServer.Reaction() {
            private boolean sawParse;
            private boolean sawBind;

            @Override
            public void react(MockServer server, Frame frame) {
                switch ((char) frame.type()) {
                    case 'P' -> {
                        parseCount.incrementAndGet();
                        sawParse = true;
                    }
                    case 'B' -> sawBind = true;
                    case 'S' -> {
                        if (sawParse && !sawBind) {
                            // prepare(): Parse + Describe.statement + Sync
                            server.send(
                                    BackendWire.parseComplete(),
                                    BackendWire.parameterDescription(),
                                    BackendWire.rowDescription("c"),
                                    BackendWire.readyForQuery('I'));
                        } else if (sawBind) {
                            if (executeCount.incrementAndGet() == 1) {
                                // The named statement vanished server-side (e.g. a function ran
                                // DISCARD ALL); autocommit, so the session stays usable ('I').
                                server.send(
                                        BackendWire.errorResponse(
                                                "ERROR", "26000", "prepared statement \"s_1\" does not exist"),
                                        BackendWire.readyForQuery('I'));
                            } else {
                                server.send(
                                        BackendWire.bindComplete(),
                                        BackendWire.dataRow("1"),
                                        BackendWire.commandComplete("SELECT 1"),
                                        BackendWire.readyForQuery('I'));
                            }
                        }
                        sawParse = false;
                        sawBind = false;
                    }
                    default -> {
                        /* Describe/Execute answered on Sync */
                    }
                }
            }
        };
        CoreConnection connection = connect(new MockServer().onMessage(script));

        try (PgResultStream rs = connection.execute("SELECT $1", List.of(1))) {
            assertTrue(rs.next(), "the transparent retry must deliver the row");
            assertEquals(1, rs.currentRow().getInt(1));
        }
        assertEquals(2, parseCount.get(), "exactly one re-Parse for the retry");
        assertEquals(2, executeCount.get(), "exactly one retry execute");
    }

    @Test
    void doesNotRetry26000InsideAFailedTransaction() { // N1.21: same guard as 0A000 (A12-M9)
        AtomicInteger parseCount = new AtomicInteger();
        MockServer.Reaction script = new MockServer.Reaction() {
            private boolean sawParse;
            private boolean sawBind;

            @Override
            public void react(MockServer server, Frame frame) {
                switch ((char) frame.type()) {
                    case 'P' -> {
                        parseCount.incrementAndGet();
                        sawParse = true;
                    }
                    case 'B' -> sawBind = true;
                    case 'S' -> {
                        if (sawParse && !sawBind) {
                            server.send(
                                    BackendWire.parseComplete(),
                                    BackendWire.parameterDescription(),
                                    BackendWire.rowDescription("c"),
                                    BackendWire.readyForQuery('I'));
                        } else if (sawBind) {
                            // The enclosing transaction is now FAILED (ReadyForQuery reports 'E').
                            server.send(
                                    BackendWire.errorResponse(
                                            "ERROR", "26000", "prepared statement \"s_1\" does not exist"),
                                    BackendWire.readyForQuery('E'));
                        }
                        sawParse = false;
                        sawBind = false;
                    }
                    default -> {
                        /* Describe/Execute answered on Sync */
                    }
                }
            }
        };
        CoreConnection connection = connect(new MockServer().onMessage(script));

        PgException error = assertThrows(
                PgException.class,
                () -> connection.execute("SELECT $1", List.of(1)).close());
        assertEquals("26000", error.sqlState(), "the original 26000 must surface, not a masking 25P02");
        assertEquals(1, parseCount.get(), "must not re-Parse inside the failed transaction");
    }

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .prepareThreshold(1) // promote on the first execute so it takes the named/prepared path
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }
}
