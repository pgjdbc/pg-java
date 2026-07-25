package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.auth.TrustAuthenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.internal.StartupOrchestrator;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.MockServer;
import org.postgresql.client.core.transport.Transport;

/**
 * Pins A7-F6 / N1.12 F6: a bounded {@code isValid} must restore the <em>effective</em> socket read
 * timeout (a live {@code setNetworkTimeout}) in its finally, not the immutable config default -- else
 * a pool's validation query silently erases every application network timeout.
 */
class CoreConnectionNetworkTimeoutTest {

    private static final Duration CONFIG_SOCKET_TIMEOUT = Duration.ofSeconds(30);

    /** A transport wrapper that records the most recent read timeout while delegating I/O. */
    private static final class RecordingTransport implements Transport {
        private final Transport delegate;
        Duration lastReadTimeout;

        RecordingTransport(Transport delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            return delegate.read(buffer, offset, length);
        }

        @Override
        public void write(byte[] data, int offset, int length) {
            delegate.write(data, offset, length);
        }

        @Override
        public void flush() {
            delegate.flush();
        }

        @Override
        public void setReadTimeout(Duration timeout) {
            lastReadTimeout = timeout;
            delegate.setReadTimeout(timeout);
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

    /** Connects over a mock server (trust auth) that answers a SELECT 1 liveness probe. */
    private static CoreConnection connect(RecordingTransport transport) {
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host("h")
                .user("app")
                .database("appdb")
                .socketTimeout(CONFIG_SOCKET_TIMEOUT)
                .build();
        WireChannel channel = new WireChannel(transport, SizeLimits.unlimited());
        StartupResult startup = new StartupOrchestrator(
                        channel, config, HostAndPort.of("h"), TrustAuthenticator.INSTANCE, PgConnectionListener.NO_OP)
                .run();
        return new CoreConnection(channel, config, startup, HostAndPort.of("h"), PgConnectionListener.NO_OP);
    }

    private static MockServer livenessServer() {
        MockServer server = new MockServer()
                .onStartup((s, f) -> s.send(BackendWire.authenticationOk(), BackendWire.readyForQuery('I')));
        return server.onMessage((s, f) -> s.send(
                BackendWire.rowDescription("c"),
                BackendWire.dataRow("1"),
                BackendWire.commandComplete("SELECT 1"),
                BackendWire.readyForQuery('I')));
    }

    @Test
    void isValidPreservesLiveNetworkTimeout() {
        RecordingTransport transport = new RecordingTransport(livenessServer());
        CoreConnection connection = connect(transport);

        connection.setNetworkTimeout(Duration.ofSeconds(5));
        connection.isValid(Duration.ofSeconds(2));

        // The bounded check set 2s during the probe, but the finally must restore the application's
        // 5s override, not the 30s config default.
        assertEquals(Duration.ofSeconds(5), transport.lastReadTimeout);
    }

    @Test
    void isValidRestoresConfigDefaultWithoutOverride() {
        RecordingTransport transport = new RecordingTransport(livenessServer());
        CoreConnection connection = connect(transport);

        connection.isValid(Duration.ofSeconds(2));

        // With no setNetworkTimeout override, the effective timeout is the config default.
        assertEquals(CONFIG_SOCKET_TIMEOUT, transport.lastReadTimeout);
    }
}
