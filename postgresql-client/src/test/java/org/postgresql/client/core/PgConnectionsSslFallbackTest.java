package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.transport.BackendWire;
import org.postgresql.client.core.transport.LoopbackPgServer;
import org.postgresql.client.core.transport.MockServer;

/**
 * The TLS fallback dance is scoped to transport establishment: a failure after the
 * StartupMessage went out must not open a second connection, because that would resend the
 * credential over the fallback transport (audit H-2).
 */
@Timeout(15)
class PgConnectionsSslFallbackTest {

    private static PgConnectionConfig config(LoopbackPgServer server, SslMode mode) {
        return PgConnectionConfig.builder()
                .host(server.host(), server.port())
                .user("app")
                .password("s3cret")
                .database("appdb")
                .sslMode(mode)
                .forceSessionDefaults(false)
                // The point of this test is the retry, so the password has to actually be sent;
                // the plaintext-disclosure gate (N2.9) would otherwise refuse before it goes out.
                .allowUnencryptedPasswordAuth(true)
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .socketTimeout(java.time.Duration.ofSeconds(5))
                .build();
    }

    @Test
    void authFailureDoesNotRetryOnTheFallbackTransport() throws IOException {
        // sslmode=allow attempts plaintext first and TLS second, so the fallback attempt is live
        // when the first attempt fails. The server takes the credential and answers FATAL -- the
        // shape a MITM uses to farm a retry. The driver must surface the auth failure as-is.
        AtomicInteger passwordsReceived = new AtomicInteger();
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> out.write(BackendWire.authenticationCleartextPassword()))
                    .onMessage((frame, out) -> {
                        passwordsReceived.incrementAndGet();
                        out.write(BackendWire.errorResponse("FATAL", "28P01", "password authentication failed"));
                    });

            assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config(server, SslMode.ALLOW)));

            assertEquals(1, server.connections(), "the failed login was retried on the fallback transport");
            assertEquals(1, passwordsReceived.get(), "the credential was sent twice");
        }
    }

    @Test
    void declinedTlsStillFallsBackToPlaintext() throws IOException {
        // The legitimate half of the dance: under prefer, a server that answers the SSLRequest
        // with 'N' still gets a plaintext reconnect.
        try (LoopbackPgServer server = LoopbackPgServer.start()) {
            server.onStartup((frame, out) -> {
                if (MockServer.isEncryptionRequest(frame)) {
                    out.write('N');
                    return;
                }
                writeAll(
                        out,
                        BackendWire.authenticationOk(),
                        BackendWire.parameterStatus("client_encoding", "UTF8"),
                        BackendWire.readyForQuery('I'));
            });

            try (CoreConnection connection = (CoreConnection) PgConnections.connect(config(server, SslMode.PREFER))) {
                assertTrue(connection.isOpen());
            }
            assertEquals(2, server.connections(), "the plaintext retry reuses the declined socket");
        }
    }

    private static void writeAll(OutputStream out, byte[]... messages) throws IOException {
        for (byte[] message : messages) {
            out.write(message);
        }
    }
}
