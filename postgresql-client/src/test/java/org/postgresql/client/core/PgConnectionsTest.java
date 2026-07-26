package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.auth.Authenticator;
import org.postgresql.client.core.internal.HostAndPort;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.LoopbackPgServer;

/**
 * End-to-end trust-auth startup (C6.2) over the real {@link org.postgresql.client.core.transport.SocketTransport}
 * and a loopback fake PostgreSQL server -- no Docker. The real-PostgreSQL integration test
 * (Testcontainers) is deferred.
 */
@Timeout(15)
class PgConnectionsTest {

    private static void writeAll(OutputStream out, byte[]... messages) throws IOException {
        for (byte[] message : messages) {
            out.write(message);
        }
    }

    private static PgConnectionConfig config(LoopbackPgServer server) {
        return PgConnectionConfig.builder()
                .host(server.host(), server.port())
                .user("app")
                .database("appdb")
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .socketTimeout(java.time.Duration.ofSeconds(5))
                // The loopback fake speaks plaintext only; be explicit so the test does not
                // inherit the PREFER default and attempt an SSLRequest the fake cannot answer.
                .sslMode(SslMode.DISABLE)
                // The fake answers only the scripted startup/query; it does not implement the
                // post-connect SET round-trips that forcing session defaults would issue.
                .forceSessionDefaults(false)
                .build();
    }

    @Test
    void connectsWithTrustAuthEndToEnd() throws IOException {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("server_version_num", "180000"),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.backendKeyData(7, 8),
                    BackendWire.readyForQuery('I')));

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config(server))) {
                assertTrue(connection.isOpen());
                assertEquals("180000", connection.parameters().get("server_version_num"));
                assertEquals(7, connection.backendKeyData().processId());
                // Protocol 3.0 form: the secret is a fixed 4-byte value.
                assertEquals(4, connection.backendKeyData().secretKeyLength());
                assertTrue(connection.capabilities().supportsScram());
                assertEquals(18, connection.capabilities().serverVersion().major());
            }
        }
    }

    @Test
    void refusesStandardConformingStringsOff() throws IOException {
        // With forceSessionDefaults on (the default), the driver refuses a server that reports
        // standard_conforming_strings=off, since the JDBC lexer would mis-lex backslash-escaped
        // quotes. The other forced defaults are reported already-matching so no SET round-trip is
        // issued before the refusal fires. (analysis-004 F18)
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.parameterStatus("DateStyle", "ISO, MDY"),
                    BackendWire.parameterStatus("IntervalStyle", "iso_8601"),
                    BackendWire.parameterStatus("standard_conforming_strings", "off"),
                    BackendWire.readyForQuery('I')));

            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host(server.host(), server.port())
                    .user("app")
                    .database("appdb")
                    .sslMode(SslMode.DISABLE)
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketTimeout(java.time.Duration.ofSeconds(5))
                    .build();

            PgConnectionException e = assertThrows(PgConnectionException.class, () -> PgConnections.connect(config));
            assertTrue(e.getMessage().contains("standard_conforming_strings"), e.getMessage());
        }
    }

    @Test
    void codecContextIsCachedUntilSessionStateChanges() throws IOException {
        // codecContext() is on the per-value decode hot path; it must reuse one immutable context
        // and only rebuild when the session state actually changes (misc-improvements Finding 1).
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.backendKeyData(7, 8),
                    BackendWire.readyForQuery('I')));

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config(server))) {
                org.postgresql.client.core.codec.CodecContext first = connection.codecContext();
                // Repeated access with no state change returns the very same instance (no allocation).
                assertSame(first, connection.codecContext());
                assertEquals(java.nio.charset.StandardCharsets.UTF_8, first.encoding());

                // A live client_encoding change replaces the session state, so the context rebuilds.
                connection.applyParameterStatus("client_encoding", "LATIN1");
                org.postgresql.client.core.codec.CodecContext second = connection.codecContext();
                assertNotSame(first, second);
                assertEquals(java.nio.charset.StandardCharsets.ISO_8859_1, second.encoding());
                assertSame(second, connection.codecContext());
            }
        }
    }

    @Test
    void fatalErrorDuringConnectThrowsAndClosesTransport() throws IOException {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) ->
                    out.write(BackendWire.errorResponse("FATAL", "28P01", "password authentication failed")));

            assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config(server)));
        }
    }

    @Test
    void multiHostFailsOverToReachableHost() throws IOException {
        // Multi-host is supported: connect tries the hosts in order and uses the first
        // reachable one. The .invalid TLD never resolves, so the first host is skipped and
        // the loopback fake (second) serves the connection.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.readyForQuery('I')));

            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host("nonexistent.invalid", 5432)
                    .host(server.host(), server.port())
                    .user("app")
                    .database("appdb")
                    .sslMode(SslMode.DISABLE)
                    .forceSessionDefaults(false)
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketTimeout(java.time.Duration.ofSeconds(5))
                    .build();

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config)) {
                assertTrue(connection.isOpen());
                // The connection records the host it landed on (not firstHost), so out-of-band
                // cancellation targets the right server under failover (analysis-004 F7).
                assertEquals(new HostAndPort(server.host(), server.port()), connection.connectedHost());
            }
        }
    }

    @Test
    void selectOneEndToEndOverRealSocket() throws IOException {
        // Milestone M1 over the real SocketTransport (loopback, no Docker).
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                            out,
                            BackendWire.authenticationOk(),
                            BackendWire.parameterStatus("client_encoding", "UTF8"),
                            BackendWire.readyForQuery('I')))
                    .onMessage((frame, out) -> writeAll(
                            out,
                            BackendWire.rowDescription("?column?"),
                            BackendWire.dataRow("1"),
                            BackendWire.commandComplete("SELECT 1"),
                            BackendWire.readyForQuery('I')));

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config(server));
                    PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.currentRow().getInt(1));
                assertFalse(rs.next());
                assertEquals("SELECT", rs.summary().command());
            }
        }
    }

    @Test
    void loginTimeoutFiresWhenAuthStalls() throws IOException {
        // The server accepts the startup message but never sends an auth reply, so the client
        // blocks reading the handshake. loginTimeout bounds the whole login (not just one read),
        // closes the transport, and surfaces a PgTimeoutException. socketTimeout is left long so
        // only the login deadline can trip.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> {
                // intentionally silent: stall the handshake after StartupMessage
            });

            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host(server.host(), server.port())
                    .user("app")
                    .database("appdb")
                    .sslMode(SslMode.DISABLE)
                    .forceSessionDefaults(false)
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketTimeout(java.time.Duration.ofSeconds(5))
                    .loginTimeout(java.time.Duration.ofMillis(250))
                    .build();

            PgTimeoutException timeout = assertThrows(PgTimeoutException.class, () -> PgConnections.connect(config));
            assertTrue(timeout.getMessage().contains("login"), timeout.getMessage());
            // The deadline interrupts the connecting thread; the flag must not leak past connect().
            assertFalse(Thread.currentThread().isInterrupted());
        }
    }

    @Test
    @Timeout(30)
    void loginTimeoutCoversTheSslPreferRetry() throws IOException {
        // A server that accepts TCP and never answers anything -- not even the SSLRequest probe.
        // Under sslmode=prefer the login deadline fires during the TLS attempt and closes that
        // socket; the failure is retryable, but the plaintext retry must NOT proceed: the
        // one-shot deadline is already spent, so a second attempt would block on the silent
        // server with no deadline at all (this hung the pgjdbc suite's LoginTimeoutTest for 40
        // minutes before the retry-loop expiry check existed). socketTimeout is deliberately
        // long so only the login deadline can produce a timely failure.
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host(silent.getInetAddress().getHostAddress(), silent.getLocalPort())
                    .user("app")
                    .database("appdb")
                    .sslMode(SslMode.PREFER)
                    .forceSessionDefaults(false)
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketTimeout(java.time.Duration.ofSeconds(20))
                    .loginTimeout(java.time.Duration.ofMillis(250))
                    .build();

            long start = System.nanoTime();
            PgTimeoutException timeout = assertThrows(PgTimeoutException.class, () -> PgConnections.connect(config));
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            assertTrue(timeout.getMessage().contains("login"), timeout.getMessage());
            // Well under the 20s socket timeout: the deadline, not the socket, ended the login.
            assertTrue(
                    elapsedMillis < 5_000,
                    "login took " + elapsedMillis + "ms; the spent deadline did not stop the retry");
            assertFalse(Thread.currentThread().isInterrupted());
        }
    }

    @Test
    @Timeout(30)
    void isValidZeroRespectsTheStandingNetworkTimeout() throws IOException {
        // isValid(0) means "no additional bound" -- it must not clear the standing network
        // timeout. The server completes the handshake and then goes silent, so the validation
        // probe blocks; the 300ms network timeout must end it with false, promptly.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.readyForQuery('I')));
            // No scripted query handler: the SELECT 1 probe gets no reply.

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config(server))) {
                connection.setNetworkTimeout(java.time.Duration.ofMillis(300));
                long start = System.nanoTime();
                boolean valid = connection.isValid(java.time.Duration.ZERO);
                long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
                assertFalse(valid, "a silent server must fail validation");
                assertTrue(
                        elapsedMillis < 5_000,
                        "isValid(0) took " + elapsedMillis + "ms; the standing network timeout was not honored");
            }
        }
    }

    @Test
    void handshakeErrorDisarmsTheLoginTimer() throws IOException {
        // An Error (not a RuntimeException) escaping the handshake must still disarm the login
        // deadline; otherwise the timer fires later and interrupts a thread that has moved on to
        // unrelated work (A7-F8). The server requests cleartext auth so the authenticator runs.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> out.write(BackendWire.authenticationCleartextPassword()));

            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host(server.host(), server.port())
                    .user("app")
                    .database("appdb")
                    .sslMode(SslMode.DISABLE)
                    .forceSessionDefaults(false)
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketTimeout(java.time.Duration.ofSeconds(5))
                    .loginTimeout(java.time.Duration.ofMillis(200))
                    .build();

            Authenticator throwsError = (request, exchange) -> {
                throw new AssertionError("boom during auth");
            };

            assertThrows(
                    AssertionError.class, () -> PgConnections.connect(config, throwsError, PgConnectionListener.NO_OP));

            // Wait well past the 200ms loginTimeout: a still-armed deadline would interrupt us here.
            boolean interrupted;
            try {
                Thread.sleep(500);
                interrupted = Thread.interrupted();
            } catch (InterruptedException e) {
                interrupted = true;
            }
            assertFalse(interrupted, "a handshake Error must not leave the login timer armed");
        }
    }

    @Test
    void loginTimeoutDoesNotTripFastHandshake() throws IOException {
        // A handshake well within loginTimeout succeeds and leaves no interrupt behind.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.readyForQuery('I')));

            PgConnectionConfig config = PgConnectionConfig.builder()
                    .host(server.host(), server.port())
                    .user("app")
                    .database("appdb")
                    .sslMode(SslMode.DISABLE)
                    .forceSessionDefaults(false)
                    .connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketTimeout(java.time.Duration.ofSeconds(5))
                    .loginTimeout(java.time.Duration.ofSeconds(10))
                    .build();

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config)) {
                assertTrue(connection.isOpen());
            }
            assertFalse(Thread.currentThread().isInterrupted());
        }
    }

    @Test
    void closeIsIdempotent() throws IOException {
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> writeAll(
                    out,
                    BackendWire.authenticationOk(),
                    // Report client_encoding so session bootstrap resolves it from ParameterStatus
                    // instead of issuing a SHOW the fake would not answer.
                    BackendWire.parameterStatus("client_encoding", "UTF8"),
                    BackendWire.readyForQuery('I')));

            CoreConnection connection = (CoreConnection) PgConnections.connect(config(server));
            connection.close();
            connection.close(); // no error
            assertFalse(connection.isOpen());
        }
    }
}
