package com.jackdb.pgjava.core.transport;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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
}
