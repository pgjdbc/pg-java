package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.core.auth.TrustAuthenticator;
import com.jackdb.pgjava.core.transport.BackendWire;
import com.jackdb.pgjava.core.transport.MockServer;
import com.jackdb.pgjava.protocol.framing.Frame;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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
