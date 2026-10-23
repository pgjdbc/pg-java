package org.postgresql.ds;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.postgresql.ds.common.BaseDataSource;
import org.postgresql.xa.PGXADataSource;

/**
 * The pooling and XA sources pass the whole host list to the native driver: with the first host
 * down, the connection must move on to the second instead of failing on the only host it was given.
 */
@Timeout(30)
class DataSourceMultiHostTest {

    private static final byte[] FATAL = fatal();

    private static byte[] fatal() {
        byte[] body = "SFATAL\0C28000\0Mstop\0\0".getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(5 + body.length)
                .put((byte) 'E')
                .putInt(4 + body.length)
                .put(body)
                .array();
    }

    @Test
    void connectionPoolDataSourceTriesTheSecondHost() throws Exception {
        PGConnectionPoolDataSource ds = new PGConnectionPoolDataSource();
        assertReachesSecondHost(ds, ds::getPooledConnection);
    }

    @Test
    void xaDataSourceTriesTheSecondHost() throws Exception {
        PGXADataSource ds = new PGXADataSource();
        assertReachesSecondHost(ds, ds::getXAConnection);
    }

    private static void assertReachesSecondHost(BaseDataSource ds, Executable connect) throws Exception {
        int deadPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            deadPort = probe.getLocalPort(); // closed again before the connect, so nothing listens
        }
        AtomicBoolean reached = new AtomicBoolean();
        try (ServerSocket second = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread acceptor = Thread.ofVirtual().start(() -> answerWithFatal(second, reached));
            ds.setServerNames(new String[] {"127.0.0.1", "127.0.0.1"});
            ds.setPortNumbers(new int[] {deadPort, second.getLocalPort()});
            ds.setDatabaseName("db");
            ds.setUser("alice");
            ds.setSslMode("disable");
            ds.setLoginTimeout(5);

            assertThrows(SQLException.class, connect);
            second.close();
            acceptor.join(5000);
        }
        assertTrue(reached.get(), "the second host never saw a startup message");
    }

    private static void answerWithFatal(ServerSocket server, AtomicBoolean reached) {
        try (Socket socket = server.accept()) {
            socket.setSoTimeout(5000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            int length = in.readInt();
            in.readFully(new byte[length - 4]);
            reached.set(true);
            OutputStream out = socket.getOutputStream();
            out.write(FATAL);
            out.flush();
        } catch (IOException e) {
            // the listener was closed without a connection, which the assertion reports
        }
    }
}
