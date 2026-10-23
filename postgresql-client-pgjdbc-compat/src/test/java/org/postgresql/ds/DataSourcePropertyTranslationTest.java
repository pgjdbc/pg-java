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
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.postgresql.ds.common.BaseDataSource;
import org.postgresql.xa.PGXADataSource;

/**
 * The pooling and XA sources build a native data source directly, so they must translate the
 * pgjdbc property spellings as the compat driver does: an untranslated {@code requireAuth} reached
 * the native driver as an unknown key and was sent to the server instead of being enforced.
 */
@Timeout(30)
class DataSourcePropertyTranslationTest {

    private static final int SSL_REQUEST_CODE = 80877103;

    @Test
    void connectionPoolDataSourceEnforcesRequireAuth() throws Exception {
        PGConnectionPoolDataSource ds = new PGConnectionPoolDataSource();
        assertRefusesCleartext(ds, ds::getPooledConnection);
    }

    @Test
    void xaDataSourceEnforcesRequireAuth() throws Exception {
        PGXADataSource ds = new PGXADataSource();
        assertRefusesCleartext(ds, ds::getXAConnection);
    }

    @Test
    void simpleDataSourceEnforcesRequireAuth() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        assertRefusesCleartext(ds, ds::getConnection);
    }

    private static void assertRefusesCleartext(BaseDataSource ds, Executable connect) throws Exception {
        AtomicBoolean passwordSent = new AtomicBoolean();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread acceptor = Thread.ofVirtual().start(() -> askForCleartext(server, passwordSent));
            ds.setServerName("127.0.0.1");
            ds.setPortNumber(server.getLocalPort());
            ds.setDatabaseName("db");
            ds.setUser("alice");
            ds.setPassword("secret");
            ds.setSslMode("disable");
            ds.setProperty("requireAuth", "scram-sha-256");
            ds.setLoginTimeout(5);

            SQLException e = assertThrows(SQLException.class, connect);
            server.close();
            assertFalse(passwordSent.get(), "the password reached the server");
            assertTrue(String.valueOf(e.getMessage()).contains("require_auth"), String.valueOf(e.getMessage()));
            acceptor.join(5000);
        }
    }

    /** Answers the startup message with AuthenticationCleartextPassword and records a reply. */
    private static void askForCleartext(ServerSocket server, AtomicBoolean passwordSent) {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                int length = in.readInt();
                int code = in.readInt();
                in.readFully(new byte[length - 8]);
                if (code == SSL_REQUEST_CODE) {
                    continue; // sslmode=disable sends none; anything else is not this test's concern
                }
                out.write(ByteBuffer.allocate(9)
                        .put((byte) 'R')
                        .putInt(8)
                        .putInt(3)
                        .array());
                out.flush();
                if (in.read() == 'p') {
                    passwordSent.set(true);
                }
            } catch (IOException e) {
                // The client hung up, or the test closed the listener.
            }
        }
    }
}
