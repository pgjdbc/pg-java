package org.postgresql.ds;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Every compat data source honors the configured {@code sslmode}: against a server that declines
 * TLS, {@code sslmode=require} must refuse before a plaintext startup message is sent.
 */
@Timeout(30)
class DataSourceTlsPolicyTest {

    private static final int SSL_REQUEST_CODE = 80877103;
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
    void simpleDataSourceRefusesPlaintext() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        assertRefusesPlaintext(ds, ds::getConnection);
    }

    @Test
    void connectionPoolDataSourceRefusesPlaintext() throws Exception {
        PGConnectionPoolDataSource ds = new PGConnectionPoolDataSource();
        assertRefusesPlaintext(ds, ds::getPooledConnection);
    }

    @Test
    void xaDataSourceRefusesPlaintext() throws Exception {
        PGXADataSource ds = new PGXADataSource();
        assertRefusesPlaintext(ds, ds::getXAConnection);
    }

    private static void assertRefusesPlaintext(BaseDataSource ds, Executable connect) throws Exception {
        AtomicBoolean startupSent = new AtomicBoolean();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread acceptor = Thread.ofVirtual().start(() -> declineTls(server, startupSent));
            ds.setServerName("127.0.0.1");
            ds.setPortNumber(server.getLocalPort());
            ds.setDatabaseName("db");
            ds.setUser("alice");
            ds.setPassword("secret");
            ds.setSslMode("require");
            ds.setLoginTimeout(5);

            SQLException e = assertThrows(SQLException.class, connect);
            server.close();
            assertFalse(startupSent.get(), "a plaintext startup message reached the server");
            assertTrue(String.valueOf(e.getMessage()).contains("TLS"), String.valueOf(e.getMessage()));
            acceptor.join(5000);
        }
    }

    /**
     * Answers 'N' to SSLRequest and records whether a startup message follows, failing that login
     * with a FATAL so a client that does fall back to plaintext errors out instead of waiting.
     */
    private static void declineTls(ServerSocket server, AtomicBoolean startupSent) {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                while (true) {
                    int length = in.readInt();
                    int code = in.readInt();
                    in.readFully(new byte[length - 8]);
                    if (code != SSL_REQUEST_CODE) {
                        startupSent.set(true);
                        out.write(FATAL);
                        out.flush();
                        break;
                    }
                    out.write('N');
                    out.flush();
                }
            } catch (IOException e) {
                // The client hung up, or the test closed the listener.
            }
        }
    }
}
