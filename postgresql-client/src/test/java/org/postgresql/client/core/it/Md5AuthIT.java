package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.postgresql.client.core.PgAuthenticationException;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.RequireAuth;
import org.postgresql.client.core.SslMode;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * Exercises the {@code AuthenticationMD5Password} flow ({@code Md5Mechanism}) against a real
 * PostgreSQL configured for md5 host authentication (ADR-0009, ADR-0003).
 *
 * <p>Forcing genuine md5 takes two steps. {@code POSTGRES_HOST_AUTH_METHOD=md5} sets
 * {@code host ... md5} in {@code pg_hba.conf}, but since PostgreSQL 14 the bootstrap password is
 * stored as SCRAM by default, and the server silently upgrades an md5 hba line to SCRAM when the
 * stored secret is SCRAM. So an init script re-stores the password under
 * {@code password_encryption=md5}; only then does the backend actually request md5, driving the
 * driver's md5 code path rather than SCRAM.
 *
 * <p>A single container is shared across the JVM and reaped by Testcontainers' Ryuk on exit. The
 * image honors the same {@code pg.it.image} system property as the rest of the IT suite.
 */
@Timeout(120)
@DisabledIfSystemProperty(
        named = AbstractPostgresIT.HOST_PROPERTY,
        matches = ".*",
        disabledReason = "provisions its own container; pg.it.host targets an external server")
class Md5AuthIT {

    /**
     * Init script (run by the entrypoint after initdb, over the local trust socket) that re-stores
     * the bootstrap password as an md5 hash so md5 authentication is genuinely used. Only 10+
     * needs it: pre-10 servers have no SCRAM and already store the bootstrap password as md5
     * (and their boolean {@code password_encryption} rejects the value {@code 'md5'}).
     */
    private static final String MD5_PASSWORD_SCRIPT = "#!/bin/bash\n" + "set -e\n"
            + "vnum=$(psql -At --username \"$POSTGRES_USER\" --dbname \"$POSTGRES_DB\""
            + " -c 'SHOW server_version_num')\n"
            + "if [ \"$vnum\" -ge 100000 ]; then\n"
            + "psql -v ON_ERROR_STOP=1 --username \"$POSTGRES_USER\" --dbname \"$POSTGRES_DB\" <<EOSQL\n"
            + "SET password_encryption = 'md5';\n"
            + "ALTER ROLE \"$POSTGRES_USER\" WITH PASSWORD '$POSTGRES_PASSWORD';\n"
            + "EOSQL\n"
            + "fi\n";

    private static final PostgreSQLContainer<?> POSTGRES = startMd5Container();

    private static PostgreSQLContainer<?> startMd5Container() {
        String image = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, "postgres:17");
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        container.withEnv("POSTGRES_HOST_AUTH_METHOD", "md5");
        container.withCopyToContainer(
                Transferable.of(MD5_PASSWORD_SCRIPT, 0755), "/docker-entrypoint-initdb.d/01-md5-password.sh");
        container.start();
        return container;
    }

    private static PgConnectionConfig.Builder connectionConfig() {
        return PgConnectionConfig.builder()
                .host(POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
                .user(POSTGRES.getUsername())
                .password(POSTGRES.getPassword())
                .database(POSTGRES.getDatabaseName())
                .sslMode(SslMode.DISABLE)
                // md5 over an unencrypted socket is what this harness exists to exercise, and it is
                // exactly what the plaintext-credential gate refuses by default (N2.9). Opt in, the
                // way a deployment with a legacy md5 server has to.
                .allowUnencryptedPasswordAuth(true)
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
    }

    @Test
    void md5OverPlaintextIsRefusedWithoutTheOptIn() {
        // The gate itself, against a server that really does ask for md5: the default refuses
        // before the digest goes out, and says how to proceed.
        PgConnectionConfig config =
                connectionConfig().allowUnencryptedPasswordAuth(false).build();

        PgAuthenticationException e =
                assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));

        assertTrue(e.getMessage().contains("refusing md5 authentication"), e.getMessage());
        assertTrue(e.getMessage().contains("allowUnencryptedPasswordAuth=true"), e.getMessage());
    }

    @Test
    void md5AuthConnectsAndRoundTrips() {
        try (PgConnection connection = PgConnections.connect(connectionConfig().build())) {
            assertTrue(connection.isOpen(), "md5 authentication should complete and open the connection");
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
            // Confirm the server genuinely used md5 (not an auto-upgraded SCRAM): the stored
            // secret must be md5-format, which is the only case where an md5 hba stays md5.
            try (PgResultStream rs =
                    connection.execute("SELECT rolpassword LIKE 'md5%' FROM pg_authid WHERE rolname = current_user")) {
                assertTrue(rs.next(), "pg_authid should report the current role");
                assertEquals(Boolean.TRUE, rs.currentRow().getBoolean(1), "the stored password should be md5-format");
            }
        }
    }

    @Test
    void wrongPasswordFailsAuthentication() {
        PgConnectionConfig config =
                connectionConfig().password("definitely-not-the-password").build();
        assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));
    }

    @Test
    void requireAuthMd5IsSatisfied() {
        PgConnectionConfig config =
                connectionConfig().requireAuth(RequireAuth.fromString("md5")).build();
        try (PgConnection connection = PgConnections.connect(config)) {
            assertTrue(connection.isOpen(), "require_auth=md5 should accept the server's md5 request");
        }
    }

    @Test
    void requireAuthForbiddingMd5FailsClosed() {
        // Downgrade protection: the server requests md5 but the policy forbids it.
        PgConnectionConfig config =
                connectionConfig().requireAuth(RequireAuth.fromString("!md5")).build();
        assertThrows(PgAuthenticationException.class, () -> PgConnections.connect(config));
    }
}
