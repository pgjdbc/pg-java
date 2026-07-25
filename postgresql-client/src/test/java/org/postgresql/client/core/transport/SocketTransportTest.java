package org.postgresql.client.core.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.PgTimeoutException;
import org.postgresql.client.core.internal.HostAndPort;

/**
 * Exercises {@link SocketTransport} against a local loopback server (no Docker, no real
 * PostgreSQL). A real-PostgreSQL integration test is a separate concern.
 */
@Timeout(15)
class SocketTransportTest {

    /** Starts a loopback server that runs {@code handler} per accepted connection. */
    private static ServerSocket startServer(Consumer<Socket> handler) throws IOException {
        ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
        Thread thread = new Thread(() -> {
            try (Socket client = server.accept()) {
                handler.accept(client);
            } catch (IOException ignored) {
                // server closed
            }
        });
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    private static HostAndPort loopback(ServerSocket server) {
        return new HostAndPort(server.getInetAddress().getHostAddress(), server.getLocalPort());
    }

    @Test
    void roundTripReadAndWrite() throws IOException {
        try (ServerSocket server = startServer(client -> {
            try {
                InputStream in = client.getInputStream();
                OutputStream out = client.getOutputStream();
                byte[] greeting = in.readNBytes(5);
                out.write(greeting); // echo back
                out.write(new byte[] {'O', 'K'});
                out.flush();
            } catch (IOException ignored) {
                // client gone
            }
        })) {
            SocketTransport transport =
                    SocketTransport.connect(loopback(server), Duration.ofSeconds(2), Duration.ofSeconds(2), true, true);
            assertTrue(transport.isOpen());

            transport.write(new byte[] {'H', 'E', 'L', 'L', 'O'});
            transport.flush();

            byte[] buffer = new byte[7];
            int total = 0;
            while (total < 7) {
                int n = transport.read(buffer, total, 7 - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            assertEquals(7, total);
            assertArrayEquals(new byte[] {'H', 'E', 'L', 'L', 'O', 'O', 'K'}, buffer);
            transport.close();
            assertFalse(transport.isOpen());
        }
    }

    @Test
    void readReturnsMinusOneOnServerClose() throws IOException {
        try (ServerSocket server = startServer(client -> {
            // close immediately
        })) {
            SocketTransport transport =
                    SocketTransport.connect(loopback(server), Duration.ofSeconds(2), Duration.ofSeconds(2), true, true);
            assertEquals(-1, transport.read(new byte[8], 0, 8));
            transport.close();
        }
    }

    @Test
    void readTimeoutThrowsPgTimeout() throws IOException, InterruptedException {
        try (ServerSocket server = startServer(client -> {
            try {
                Thread.sleep(1000); // accept but never send
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        })) {
            SocketTransport transport = SocketTransport.connect(
                    loopback(server), Duration.ofSeconds(2), Duration.ofMillis(150), true, true);
            assertThrows(PgTimeoutException.class, () -> transport.read(new byte[8], 0, 8));
            transport.close();
        }
    }
}
