package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.core.transport.Transport;

/**
 * A connection carries one operation at a time (ADR-0005). Two threads using one connection must
 * get a clean {@link PgException}, never an interleaved message sequence on the shared encoder.
 * The window that mattered is the one between the idle check and the first message going out: a
 * second thread entering it used to sail past the check and start writing over the first thread's
 * query. {@code GatedTransport} parks the first thread inside that window so the misuse is
 * reproducible rather than a race the test hopes to hit.
 */
@Timeout(20)
class ConcurrentMisuseTest {

    /** A transport that parks the next write until released, so a thread can be pinned mid-send. */
    private static final class GatedTransport implements Transport {
        private final MockServer delegate;
        private final CountDownLatch parked = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile boolean armed;

        GatedTransport(MockServer delegate) {
            this.delegate = delegate;
        }

        /** Arms the gate for the next write (startup has to get through ungated). */
        void arm() {
            armed = true;
        }

        @Override
        public void write(byte[] data, int offset, int length) {
            if (armed) {
                armed = false;
                parked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            delegate.write(data, offset, length);
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return delegate.read(buffer, offset, length);
        }

        @Override
        public void flush() {
            delegate.flush();
        }

        @Override
        public boolean isOpen() {
            return delegate.isOpen();
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    /** Answers every simple query with a one-column, one-row result. */
    private static MockServer scriptedServer(AtomicInteger queries) {
        return new MockServer().onMessage((server, frame) -> {
            if ((char) frame.type() == 'Q') {
                queries.incrementAndGet();
                server.send(
                        BackendWire.rowDescription("n"),
                        BackendWire.dataRow("1"),
                        BackendWire.commandComplete("SELECT 1"),
                        BackendWire.readyForQuery('I'));
            }
        });
    }

    private static CoreConnection connect(Transport transport, MockServer server) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .build();
        server.onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        WireChannel channel = new WireChannel(transport, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    @Test
    void aSecondThreadIsRejectedWhileTheFirstIsMidSend() throws InterruptedException {
        AtomicInteger queries = new AtomicInteger();
        MockServer server = scriptedServer(queries);
        GatedTransport gate = new GatedTransport(server);
        CoreConnection connection = connect(gate, server);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = new Thread(
                () -> {
                    try (PgResultStream rs = connection.execute("select 1")) {
                        while (rs.next()) {
                            // drain
                        }
                    } catch (RuntimeException e) {
                        failure.set(e);
                    }
                },
                "first-query");

        gate.arm();
        first.start();
        assertTrue(gate.parked.await(10, TimeUnit.SECONDS), "the first query never reached the wire");

        // The first thread is inside the send, holding the connection. Under the old check-then-set
        // guard nothing was set yet, so this second query wrote its own Query message into the same
        // encoder; now it is refused.
        PgException e = assertThrows(PgException.class, () -> connection.execute("select 2"));
        assertTrue(e.getMessage().contains("busy") || e.getMessage().contains("in use by thread"), e.getMessage());

        gate.release.countDown();
        first.join(TimeUnit.SECONDS.toMillis(10));
        assertEquals(null, failure.get(), "the first query must complete unaffected");
        assertEquals(1, queries.get(), "the rejected query must not have reached the server");

        // The connection is idle again and still usable.
        try (PgResultStream rs = connection.execute("select 3")) {
            assertTrue(rs.next());
        }
        assertEquals(2, queries.get());
        connection.close();
    }

    @Test
    void racingThreadsEitherRunOrFailCleanly() throws InterruptedException {
        // Two threads entering an idle connection at the same instant: exactly one claim can win,
        // and the loser must report the misuse rather than corrupt the exchange. Anything other
        // than a busy PgException (a decode failure, a desynced reply) means they overlapped.
        AtomicInteger queries = new AtomicInteger();
        MockServer server = scriptedServer(queries);
        CoreConnection connection = connect(server, server);
        AtomicReference<Throwable> unexpected = new AtomicReference<>();
        int rounds = 200;

        Runnable hammer = () -> {
            for (int i = 0; i < rounds; i++) {
                try (PgResultStream rs = connection.execute("select 1")) {
                    while (rs.next()) {
                        // drain
                    }
                } catch (PgException e) {
                    if (!e.getMessage().contains("busy") && !e.getMessage().contains("in use by thread")) {
                        unexpected.compareAndSet(null, e);
                        return;
                    }
                } catch (RuntimeException e) {
                    unexpected.compareAndSet(null, e);
                    return;
                }
            }
        };

        Thread a = new Thread(hammer, "hammer-a");
        Thread b = new Thread(hammer, "hammer-b");
        a.start();
        b.start();
        a.join(TimeUnit.SECONDS.toMillis(15));
        b.join(TimeUnit.SECONDS.toMillis(15));

        Throwable seen = unexpected.get();
        assertEquals(null, seen, seen == null ? "" : "concurrent misuse was not reported cleanly: " + seen);
        connection.close();
    }
}
