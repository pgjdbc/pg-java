package org.postgresql.client.core.it;

import java.time.Duration;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.SslMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for integration tests that exercise the driver through a real PgBouncer in
 * {@code transaction} pooling mode (ADR-0013, {@code docs/pooler-compatibility.md}). Unlike
 * {@link AbstractPostgresIT}, which talks to PostgreSQL directly, this base puts a transaction
 * pooler between the driver and the backend so the suite can confirm two things from the
 * outside: that {@link PgConnectionConfig.Builder#poolerCompatible()} round-trips queries
 * correctly, and that the session-scoped features the doc lists as unavailable actually
 * degrade or fail rather than silently misbehave.
 *
 * <p>Topology: a private Docker {@link Network} hosts a PostgreSQL backend reachable at the
 * alias {@code postgres-backend}, and a PgBouncer container configured for {@code POOL_MODE=
 * transaction} that connects to that backend and accepts client connections on {@code 6432}.
 * The driver connects to the published PgBouncer port; every transaction may land on a
 * different backend session, which is precisely the condition the tests probe.
 *
 * <p>Both containers are shared statically across the JVM and reaped by Ryuk at exit, matching
 * the cost model of the other IT base classes. The backend image honors the same
 * {@code pg.it.image} system property as {@link AbstractPostgresIT} so the version matrix
 * applies; PgBouncer authenticates to the backend and clients with SCRAM, so the backend is
 * initialized with {@code scram-sha-256} host auth.
 */
@DisabledIfSystemProperty(
        named = AbstractPostgresIT.HOST_PROPERTY,
        matches = ".*",
        disabledReason = "provisions its own containers; pg.it.host targets an external server")
public abstract class AbstractPgBouncerIT {

    /** Network alias the PgBouncer container uses to reach the PostgreSQL backend. */
    private static final String BACKEND_ALIAS = "postgres-backend";

    /** Port PgBouncer listens on inside its container (and the one we publish). */
    private static final int PGBOUNCER_PORT = 6432;

    private static final String DEFAULT_PG_IMAGE = "postgres:17";

    /** PgBouncer image. A pinned tag keeps the pooled behavior deterministic across CI runs. */
    private static final String PGBOUNCER_IMAGE = "edoburu/pgbouncer:v1.23.1-p3";

    /** The shared backend PostgreSQL container, started once for the JVM. */
    protected static final PostgreSQLContainer<?> POSTGRES;

    /** The shared PgBouncer container fronting the backend in transaction-pooling mode. */
    protected static final GenericContainer<?> PGBOUNCER;

    static {
        Network network = Network.newNetwork();
        POSTGRES = startBackend(network);
        PGBOUNCER = startPgBouncer(network);
    }

    /**
     * Whether the backend supports SCRAM (PG10+). Drives both the backend's host auth and the
     * AUTH_TYPE PgBouncer presents; pre-10 backends fall back to md5 on both sides.
     */
    private static boolean backendSupportsScram() {
        return AbstractPostgresIT.serverVersion().atLeastMajor(10);
    }

    private static PostgreSQLContainer<?> startBackend(Network network) {
        String image = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, DEFAULT_PG_IMAGE);
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>(
                        DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
                .withNetwork(network)
                .withNetworkAliases(BACKEND_ALIAS);
        // Force scram-sha-256 so PgBouncer authenticates to the backend with SCRAM, matching
        // the AUTH_TYPE it presents to clients. Pre-10 servers have no SCRAM (initdb would
        // reject the option) and keep the image's md5 default.
        if (backendSupportsScram()) {
            container.withEnv("POSTGRES_INITDB_ARGS", "--auth-host=scram-sha-256");
        }
        container.start();
        return container;
    }

    private static GenericContainer<?> startPgBouncer(Network network) {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(PGBOUNCER_IMAGE))
                .withNetwork(network)
                .withExposedPorts(PGBOUNCER_PORT)
                .withEnv("DB_HOST", BACKEND_ALIAS)
                .withEnv("DB_PORT", String.valueOf(PostgreSQLContainer.POSTGRESQL_PORT))
                .withEnv("DB_USER", POSTGRES.getUsername())
                .withEnv("DB_PASSWORD", POSTGRES.getPassword())
                .withEnv("DB_NAME", POSTGRES.getDatabaseName())
                .withEnv("POOL_MODE", "transaction")
                .withEnv("AUTH_TYPE", backendSupportsScram() ? "scram-sha-256" : "md5")
                .withEnv("LISTEN_PORT", String.valueOf(PGBOUNCER_PORT))
                // Keep the backend pool tiny so multiplexing across sessions is observable.
                .withEnv("MAX_CLIENT_CONN", "100")
                .withEnv("DEFAULT_POOL_SIZE", "5")
                .withEnv("ADMIN_USERS", POSTGRES.getUsername())
                .waitingFor(Wait.forListeningPort());
        container.start();
        return container;
    }

    /**
     * A connection config builder wired to the shared PgBouncer front (not the backend
     * directly). Callers add {@code poolerCompatible()} and the feature under test. SSL is
     * disabled: PgBouncer terminates plaintext here and the TLS matrix lives elsewhere.
     */
    protected static PgConnectionConfig.Builder connectionConfig() {
        return PgConnectionConfig.builder()
                .host(PGBOUNCER.getHost(), PGBOUNCER.getMappedPort(PGBOUNCER_PORT))
                .user(POSTGRES.getUsername())
                .password(POSTGRES.getPassword())
                .database(POSTGRES.getDatabaseName())
                .sslMode(SslMode.DISABLE)
                // PgBouncer authenticates with md5 over a plaintext socket, which is precisely what
                // the plaintext-credential gate refuses by default (N2.9). A pooler deployment on a
                // trusted network is the canonical reason to opt out, so the harness does what such
                // a deployment does.
                .allowUnencryptedPasswordAuth(true)
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
    }
}
