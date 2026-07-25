package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.RequireAuth;
import org.postgresql.client.core.SslMode;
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
 * password auth). Testcontainers still sets {@code POSTGRES_PASSWORD} on the container, which is
 * harmless: the hba method is trust, so the server never asks for it.
 *
 * <p>The whole class is skipped on images older than 9.4: {@code POSTGRES_HOST_AUTH_METHOD} is a
 * feature of the official image's entrypoint added in February 2020 (docker-library/postgres#658),
 * and images for versions already EOL by then (9.3 and older, last built 2016--2018) silently
 * ignore it and write an md5 hba line instead because {@code POSTGRES_PASSWORD} is set.
 */
@Timeout(120)
@DisabledIfSystemProperty(
        named = AbstractPostgresIT.HOST_PROPERTY,
        matches = ".*",
        disabledReason = "provisions its own container; pg.it.host targets an external server")
class TrustAuthIT {

    private static PostgreSQLContainer<?> postgres;

    @BeforeAll
    static void startTrustContainer() {
        String image = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, "postgres:17");
        Assumptions.assumeFalse(
                imagePredatesHostAuthMethod(image),
                "trust auth via POSTGRES_HOST_AUTH_METHOD needs an image entrypoint from 2020+;" + " the " + image
                        + " entrypoint ignores it and forces md5");
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        postgres.withEnv("POSTGRES_HOST_AUTH_METHOD", "trust");
        postgres.start();
    }

    @AfterAll
    static void stopContainer() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    /**
     * Whether the image tag names a PostgreSQL older than 9.4, the oldest version whose final
     * official image (built just before its February 2020 EOL) includes the entrypoint's
     * {@code POSTGRES_HOST_AUTH_METHOD} support. Tags without a leading version number (custom
     * images, {@code latest}) are assumed modern and run.
     */
    private static boolean imagePredatesHostAuthMethod(String image) {
        Matcher version = Pattern.compile("^(\\d+)(?:\\.(\\d+))?")
                .matcher(DockerImageName.parse(image).getVersionPart());
        if (!version.find()) {
            return false;
        }
        int major = Integer.parseInt(version.group(1));
        int minor = version.group(2) == null ? 0 : Integer.parseInt(version.group(2));
        return major < 9 || (major == 9 && minor < 4);
    }

    /** A config with NO password: trust must authenticate without any credential to send. */
    private static PgConnectionConfig.Builder connectionConfig() {
        return PgConnectionConfig.builder()
                .host(postgres.getHost(), postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
                .user(postgres.getUsername())
                .database(postgres.getDatabaseName())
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
