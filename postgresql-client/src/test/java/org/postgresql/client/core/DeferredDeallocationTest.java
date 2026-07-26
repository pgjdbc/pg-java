package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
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
import org.postgresql.client.protocol.framing.Frame;

/**
 * Pins the deferred server-statement deallocation (analysis-011 F2): a {@code deallocate} issued while
 * a result stream is open (the connection is busy) cannot send its Close, so the name is queued and
 * flushed the next time the connection returns to idle -- rather than leaking the named statement on
 * the server until reset/close. The mock counts frontend Close frames, so the deferral and the later
 * flush are directly observable.
 */
class DeferredDeallocationTest {

    /** Answers prepare (Parse+Describe+Sync), a bounded fetch (Bind+Execute+Flush), and Close+Sync. */
    private static final class Script implements MockServer.Reaction {
        int closes; // total frontend Close frames seen
        private boolean sawParse;
        private boolean sawClose;

        @Override
        public void react(MockServer server, Frame frame) {
            switch ((char) frame.type()) {
                case 'P' -> sawParse = true;
                case 'C' -> {
                    closes++;
                    sawClose = true;
                }
                case 'H' -> // Flush: the bounded execute wants its first (and only) row batch.
                    server.send(BackendWire.bindComplete(), BackendWire.dataRow("1"), BackendWire.portalSuspended());
                case 'S' -> {
                    if (sawParse) {
                        server.send(
                                BackendWire.parseComplete(),
                                BackendWire.parameterDescription(),
                                BackendWire.rowDescription1("n", Oids.INT4, ProtocolConstants.FORMAT_TEXT),
                                BackendWire.readyForQuery('I'));
                    } else if (sawClose) {
                        server.send(BackendWire.closeComplete(), BackendWire.readyForQuery('I'));
                    } else {
                        // The open stream's terminating Sync on early close.
                        server.send(BackendWire.readyForQuery('I'));
                    }
                    sawParse = false;
                    sawClose = false;
                }
                default -> {
                    /* Describe/Bind/Execute are answered on the terminating Sync/Flush */
                }
            }
        }
    }

    private static CoreConnection connect(MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(server, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void deallocateWhileBusyIsDeferredThenFlushedWhenIdle() {
        Script script = new Script();
        CoreConnection connection = connect(new MockServer().onMessage(script));

        CorePreparedStatement doomed = (CorePreparedStatement) connection.prepare("select 1");
        CorePreparedStatement streaming = (CorePreparedStatement) connection.prepare("select 1");

        // Open a bounded stream so the connection is busy, then close the other statement mid-stream.
        try (PgResultStream rs = connection.executePrepared(streaming, List.of(), 1)) {
            assertTrue(rs.next());
            doomed.close(); // deallocate while busy -> must be deferred, not sent
            assertEquals(0, script.closes, "Close must not be sent while a result stream is open");
        }

        // The connection is idle again; the next query submission drains the deferred deallocation.
        connection.invalidateTypes(); // hits the idle gate (requireIdle) without extra protocol traffic
        assertEquals(1, script.closes, "the deferred Close must be flushed once the connection is idle");
    }
}
