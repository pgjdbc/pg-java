package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.transport.LoopbackPgServer;
import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;
import com.jackdb.pgjava.protocol.framing.Frame;
import com.jackdb.pgjava.protocol.message.BackendKeyData;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Verifies the out-of-band {@code CancelRequest} targets the host the connection actually landed
 * on, not {@code config.firstHost()} (analysis-004 F7): under multi-host failover or load
 * balancing the first configured host can be a different server, making the cancel a silent
 * no-op -- and the client query timeout rides the same path.
 */
class CancellationTest {

    @Test
    void cancelConnectsToGivenHostNotFirstHost() throws Exception {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            AtomicReference<Frame> received = new AtomicReference<>();
            CountDownLatch latch = new CountDownLatch(1);
            server.onStartup((frame, out) -> {
                received.set(frame);
                latch.countDown();
            });

            // The configured FIRST host is unroutable on purpose: if the cancel regressed to
            // config.firstHost() it would never reach the loopback server and the latch would
            // never open.
            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host("nonexistent.invalid", 5432)
                    .host(server.host(), server.port())
                    .user("app")
                    .database("appdb")
                    .cancelTimeout(Duration.ofSeconds(5))
                    .build();
            byte[] secret = {1, 2, 3, 4};
            HostAndPort connectedHost = new HostAndPort(server.host(), server.port());
            Cancellation.cancel(connectedHost, config, new BackendKeyData(7, secret), false);

            assertTrue(latch.await(5, TimeUnit.SECONDS), "cancel request never reached the connected host");
            PgReadBuffer payload = received.get().payloadReader();
            assertEquals(ProtocolConstants.CANCEL_REQUEST_CODE, payload.readInt());
            assertEquals(7, payload.readInt());
            assertArrayEquals(secret, payload.readBytes(payload.remaining()));
        }
    }
}
