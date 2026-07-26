package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.LoopbackPgServer;

/**
 * The background notification listener's ownership contract (analysis-004 F10): while the
 * listener owns the socket, queries are rejected with a clear error instead of corrupting the
 * wire with concurrent reads; {@code stopListening()} returns the connection to query duty; and
 * a non-async message during listening is a protocol desync that marks the connection broken
 * rather than being silently discarded. Uses the loopback fake server (real socket) because the
 * listener needs a connection that stays open while idle.
 */
@Timeout(15)
class NotificationListenerTest {

    private static void writeAll(OutputStream out, byte[]... messages) throws IOException {
        for (byte[] message : messages) {
            out.write(message);
        }
        out.flush();
    }

    private static PgConnectionConfig config(LoopbackPgServer server) {
        return PgConnectionConfig.builder()
                .host(server.host(), server.port())
                .user("app")
                .database("appdb")
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .socketTimeout(java.time.Duration.ofSeconds(5))
                .sslMode(SslMode.DISABLE)
                .forceSessionDefaults(false)
                .build();
    }

    /** Connects over the loopback fake, capturing the server-side stream for async writes. */
    private static CoreConnection connect(LoopbackPgServer server, AtomicReference<OutputStream> serverOut) {
        server.onStartup((frame, out) -> {
            serverOut.set(out);
            writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.readyForQuery('I'));
        });
        return (CoreConnection) PgConnections.connect(config(server));
    }

    @Test
    void executeWhileListeningThrowsAndNotificationIsDelivered() throws Exception {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            AtomicReference<OutputStream> serverOut = new AtomicReference<>();
            try (CoreConnection connection = connect(server, serverOut)) {
                AtomicReference<PgNotification> received = new AtomicReference<>();
                CountDownLatch latch = new CountDownLatch(1);
                connection.startNotificationListener(n -> {
                    received.set(n);
                    latch.countDown();
                });

                PgException error = assertThrows(PgException.class, () -> connection.execute("SELECT 1"));
                assertTrue(error.getMessage().contains("notification listener"), error.getMessage());

                writeAll(serverOut.get(), BackendWire.notificationResponse(42, "chan", "hello"));
                assertTrue(latch.await(5, TimeUnit.SECONDS), "notification was not delivered");
                assertEquals(42, received.get().processId());
                assertEquals("chan", received.get().channel());
                assertEquals("hello", received.get().payload());

                connection.stopListening();
            }
        }
    }

    @Test
    void stopListeningReturnsConnectionToIdle() throws Exception {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            AtomicReference<OutputStream> serverOut = new AtomicReference<>();
            server.onMessage((frame, out) -> {
                if ((char) frame.type() == 'Q') {
                    writeAll(out, BackendWire.commandComplete("SET"), BackendWire.readyForQuery('I'));
                }
            });
            try (CoreConnection connection = connect(server, serverOut)) {
                Thread reader = connection.startNotificationListener(n -> {});
                connection.stopListening();
                assertFalse(reader.isAlive(), "reader must exit after stopListening()");

                // Back to normal query duty on the same connection.
                connection.execute("SET statement_timeout = 0").close();
                assertTrue(connection.isOpen());
            }
        }
    }

    @Test
    void throwingHandlerIsLoggedAndDroppedNotFatal() throws Exception {
        // F2: a handler bug must not silently kill the connection; the notification is dropped
        // (delivery was attempted), the listener keeps running, and later ones still deliver.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            AtomicReference<OutputStream> serverOut = new AtomicReference<>();
            try (CoreConnection connection = connect(server, serverOut)) {
                AtomicReference<PgNotification> received = new AtomicReference<>();
                CountDownLatch delivered = new CountDownLatch(2);
                connection.startNotificationListener(n -> {
                    received.set(n);
                    delivered.countDown();
                    throw new RuntimeException("handler bug");
                });

                writeAll(serverOut.get(), BackendWire.notificationResponse(1, "chan", "first"));
                writeAll(serverOut.get(), BackendWire.notificationResponse(2, "chan", "second"));
                assertTrue(delivered.await(5, TimeUnit.SECONDS), "both notifications must reach the handler");
                assertEquals("second", received.get().payload());
                assertTrue(connection.isOpen(), "a throwing handler must not break the connection");

                connection.stopListening();
                assertTrue(connection.isOpen());
            }
        }
    }

    @Test
    void unexpectedMessageWhileListeningMarksBroken() throws Exception {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            AtomicReference<OutputStream> serverOut = new AtomicReference<>();
            try (CoreConnection connection = connect(server, serverOut)) {
                Thread reader = connection.startNotificationListener(n -> {});
                // No query is in flight, so a CommandComplete is a protocol desync.
                writeAll(serverOut.get(), BackendWire.commandComplete("SELECT 1"));
                reader.join(5000);
                assertFalse(reader.isAlive(), "listener must exit on protocol desync");
                assertFalse(connection.isOpen(), "desync must mark the connection broken");
            }
        }
    }
}
