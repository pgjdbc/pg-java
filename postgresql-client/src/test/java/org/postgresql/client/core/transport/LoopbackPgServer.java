package org.postgresql.client.core.transport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

/**
 * A loopback fake PostgreSQL server over a real {@link ServerSocket} for end-to-end tests
 * of the socket transport plus orchestration, without Docker or a real database. It frames
 * the client stream (typeless startup first, then typed messages) and invokes handlers that
 * write backend responses (see {@link BackendWire}).
 */
public final class LoopbackPgServer implements AutoCloseable {

    /** Handles one client frame by writing backend bytes to {@code out}. */
    @FunctionalInterface
    public interface Handler {
        void handle(Frame frame, OutputStream out) throws IOException;
    }

    private final ServerSocket serverSocket;
    private final java.util.concurrent.atomic.AtomicInteger accepted = new java.util.concurrent.atomic.AtomicInteger();
    private volatile Handler onStartup = (frame, out) -> {};
    private volatile Handler onMessage = (frame, out) -> {};

    private LoopbackPgServer(ServerSocket serverSocket) {
        this.serverSocket = serverSocket;
    }

    public static LoopbackPgServer start() throws IOException {
        ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        LoopbackPgServer server = new LoopbackPgServer(socket);
        Thread thread = new Thread(server::serve, "loopback-pg-server");
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    public LoopbackPgServer onStartup(Handler handler) {
        this.onStartup = handler;
        return this;
    }

    public LoopbackPgServer onMessage(Handler handler) {
        this.onMessage = handler;
        return this;
    }

    public String host() {
        return serverSocket.getInetAddress().getHostAddress();
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    /** The number of client connections accepted so far (multi-host selection tests). */
    public int connections() {
        return accepted.get();
    }

    private void serve() {
        // Sequential accept loop: multi-host selection reconnects to the same server (the
        // preferred-type second pass), so one accept per server lifetime is not enough.
        while (!serverSocket.isClosed()) {
            try (Socket client = serverSocket.accept()) {
                accepted.incrementAndGet();
                serveClient(client);
            } catch (IOException ignored) {
                // client closed or server shut down; the loop exits once the socket is closed
            }
        }
    }

    private void serveClient(Socket client) throws IOException {
        OutputStream out = client.getOutputStream();
        FrameReader frames = new FrameReader();
        boolean startupPhase = true;
        byte[] buffer = new byte[4096];
        int n;
        while ((n = client.getInputStream().read(buffer)) >= 0) {
            frames.feed(buffer, 0, n);
            Frame frame;
            while ((frame = startupPhase ? frames.nextTypelessFrame() : frames.nextTypedFrame()) != null) {
                if (startupPhase) {
                    onStartup.handle(frame, out);
                    if (!MockServer.isEncryptionRequest(frame)) {
                        startupPhase = false;
                    }
                } else {
                    onMessage.handle(frame, out);
                }
                out.flush();
            }
        }
    }

    @Override
    public void close() {
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // best effort
        }
    }
}
