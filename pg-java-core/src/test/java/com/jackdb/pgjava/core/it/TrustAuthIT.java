package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgAuthenticationException;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.RequireAuth;
import com.jackdb.pgjava.core.SslMode;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Exercises trust authentication end-to-end against a real PostgreSQL configured with
 * {@code POSTGRES_HOST_AUTH_METHOD=trust} (N1.18, ADR-0009, ADR-0003): the server answers the
 * startup with {@code AuthenticationOk} directly, no credential exchange, which the driver maps to
 * {@code AuthMethod.NONE} ({@code require_auth} token {@code none}).
 *
 * <p>Covers both sides of the {@code require_auth} interplay for trust: a policy permitting
 * {@code none} must connect, and a policy forbidding it ({@code !none}) must fail closed with
 * {@link PgAuthenticationException} -- the downgrade protection for a server (or MITM) that skips
 * authentication. {@link Md5AuthIT} covers the md5 allow/forbid pair; the trust pair only exists
 * at the unit level ({@code RequireAuthTest}, {@code StartupOrchestratorTest}), so this class is
 * the end-to-end proof.
 *
 * <p>A dedicated container is used (not the shared {@link AbstractPostgresIT} one, which uses
 * password auth) and is reaped by Testcontainers' Ryuk on JVM exit, matching {@link Md5AuthIT}.
 * Testcontainers still sets {@code POSTGRES_PASSWORD} on the container, which is harmless: the
 * hba method is trust, so the server never asks for it.
 */
@Timeout(120)
class TrustAuthIT {

    private static final PostgreSQLContainer<?> POSTGRES = startTrustContainer();

    private static PostgreSQLContainer<?> startTrustContainer() {
        String image = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, "postgres:17");
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        container.withEnv("POSTGRES_HOST_AUTH_METHOD", "trust");
        container.start();
        return container;
    }

    /** A config with NO password: trust must authenticate without any credential to send. */
    private static PgConnectionConfig.Builder connectionConfig() {
        return PgConnectionConfig.builder()
                .host(POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
                .user(POSTGRES.getUsername())
                .database(POSTGRES.getDatabaseName())
                .sslMode(SslMode.DISABLE)
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
    }

    @Test
    void trustConnectsWithoutPasswordAndRoundTrips() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            assertTrue(connection.isOpen(), "trust authentication should open the connection with no password");
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
                assertFalse(rs.next(), "expected exactly one row");
            }
        }
    }

    @Test
    void requireAuthNoneIsSatisfiedByTrust() {
        PgConnectionConfig config =
                connectionConfig().requireAuth(RequireAuth.fromString("none")).build();
        try (CoreConnection connection = PgConnections.connect(config)) {
            assertTrue(connection.isOpen(), "require_auth=none should accept a trust connection");
        }
    }

    @Test
    void requireAuthForbiddingTrustFailsClosed() {
        // Downgrade protection: the server completes the handshake with no credential exchange,
        // but the policy forbids an unauthenticated session.
        PgConnectionConfig config =
                connectionConfig().requireAuth(RequireAuth.fromString("!none")).build();
        assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));
    }

    @Test
    void requireAuthDemandingCredentialsFailsAgainstTrust() {
        // An allow-list without 'none' is the other spelling of the same policy: demanding SCRAM
        // must reject a server that never asked for credentials.
        PgConnectionConfig config = connectionConfig()
                .requireAuth(RequireAuth.fromString("scram-sha-256"))
                .build();
        assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));
    }
}
