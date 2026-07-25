package org.postgresql.client.core.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.PgTimeoutException;

/**
 * Exercises {@link UnixSocketTransport} against a local AF_UNIX server (no Docker, no
 * real PostgreSQL). Requires Unix-domain socket support (Linux/macOS).
 */
@Timeout(15)
class UnixSocketTransportTest {

    @Test
    void buildsPostgresSocketPath() {
        assertEquals(
                Path.of("/var/run/postgresql/.s.PGSQL.5432"),
                UnixSocketTransport.postgresSocketPath("/var/run/postgresql", 5432));
    }

    @Test
    void roundTripOverUnixSocket() throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("pgjava-uds");
        Path socketPath = dir.resolve("test.sock");
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketPath);

        ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(address);
        Thread serverThread = new Thread(() -> {
            try (SocketChannel client = server.accept()) {
                ByteBuffer in = ByteBuffer.allocate(5);
                while (in.hasRemaining() && client.read(in) >= 0) {
                    // read 5 bytes
                }
                in.flip();
                client.write(in); // echo
                client.write(ByteBuffer.wrap(new byte[] {'O', 'K'}));
            } catch (IOException ignored) {
                // client gone
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();

        try {
            UnixSocketTransport transport = UnixSocketTransport.connect(socketPath);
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
        } finally {
            server.close();
            serverThread.join(2000);
            Files.deleteIfExists(socketPath);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    void boundedConnectSucceedsAndRestoresBlockingMode() throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("pgjava-uds-boundconnect");
        Path socketPath = dir.resolve("test.sock");
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketPath);

        ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(address);
        Thread serverThread = new Thread(() -> {
            try (SocketChannel client = server.accept()) {
                Thread.sleep(200); // reply only after a delay: a plain blocking read must wait for it
                client.write(ByteBuffer.wrap(new byte[] {'O', 'K'}));
                Thread.sleep(200);
            } catch (IOException | InterruptedException ignored) {
                // client gone
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();

        try {
            // A bounded connect must complete the same as the unbounded one for a reachable socket.
            UnixSocketTransport transport = UnixSocketTransport.connect(socketPath, Duration.ofSeconds(5));
            assertTrue(transport.isOpen());

            // The channel must be back in blocking mode after the non-blocking connect: with no read
            // timeout armed, this read blocks for the delayed reply instead of returning 0 immediately.
            byte[] buffer = new byte[2];
            int total = 0;
            while (total < 2) {
                int n = transport.read(buffer, total, 2 - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            assertEquals(2, total);
            assertArrayEquals(new byte[] {'O', 'K'}, buffer);

            transport.close();
        } finally {
            server.close();
            serverThread.join(2000);
            Files.deleteIfExists(socketPath);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    void readTimesOutWithoutClosingTheChannel() throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("pgjava-uds-timeout");
        Path socketPath = dir.resolve("test.sock");
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketPath);

        ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(address);
        Thread serverThread = new Thread(() -> {
            try (SocketChannel client = server.accept()) {
                Thread.sleep(400); // stay silent past the client's first (short) read timeout
                client.write(ByteBuffer.wrap(new byte[] {'O', 'K'}));
                Thread.sleep(300); // hold the connection open so the client can read the reply
            } catch (IOException | InterruptedException ignored) {
                // client gone
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();

        try {
            UnixSocketTransport transport = UnixSocketTransport.connect(socketPath);
            transport.setReadTimeout(Duration.ofMillis(150));

            byte[] buffer = new byte[2];
            // No data arrives within 150ms: the read must time out, not block forever.
            assertThrows(PgTimeoutException.class, () -> transport.read(buffer, 0, 2));
            // ...and the timeout must be non-destructive: the channel stays open and usable.
            assertTrue(transport.isOpen(), "a read timeout must not close the channel");

            // Clearing the timeout restores blocking reads; the buffered reply is still there.
            transport.setReadTimeout(null);
            int total = 0;
            while (total < 2) {
                int n = transport.read(buffer, total, 2 - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            assertEquals(2, total);
            assertArrayEquals(new byte[] {'O', 'K'}, buffer);

            transport.close();
        } finally {
            server.close();
            serverThread.join(2000);
            Files.deleteIfExists(socketPath);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    void blockingReadHasNoTimeoutByDefault() throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("pgjava-uds-blocking");
        Path socketPath = dir.resolve("test.sock");
        UnixDomainSocketAddress address = UnixDomainSocketAddress.of(socketPath);

        ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(address);
        Thread serverThread = new Thread(() -> {
            try (SocketChannel client = server.accept()) {
                Thread.sleep(250); // delay well past any accidental short timeout
                client.write(ByteBuffer.wrap(new byte[] {'H', 'I'}));
                Thread.sleep(200);
            } catch (IOException | InterruptedException ignored) {
                // client gone
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();

        try {
            UnixSocketTransport transport = UnixSocketTransport.connect(socketPath);

            // No read timeout armed: the read must block for the delayed bytes rather than throw.
            byte[] buffer = new byte[2];
            int total = 0;
            while (total < 2) {
                int n = transport.read(buffer, total, 2 - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            assertEquals(2, total);
            assertArrayEquals(new byte[] {'H', 'I'}, buffer);

            transport.close();
        } finally {
            server.close();
            serverThread.join(2000);
            Files.deleteIfExists(socketPath);
            Files.deleteIfExists(dir);
        }
    }
}
