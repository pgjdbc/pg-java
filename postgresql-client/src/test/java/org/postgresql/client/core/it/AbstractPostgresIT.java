package org.postgresql.client.core.it;

import java.time.Duration;
import org.junit.jupiter.api.Assumptions;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.ProtocolVersionPolicy;
import org.postgresql.client.core.ServerVersion;
import org.postgresql.client.core.SslMode;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for integration tests that run against a real PostgreSQL started with
 * Testcontainers (ADR-0003, C0.10). These tests are named {@code *IT} and run only under
 * the {@code integration-tests} Maven profile via Failsafe, so a plain {@code mvn test}
 * never touches Docker.
 *
 * <p>A single container is shared across every {@code *IT} class in the JVM: it is started
 * once on first use and torn down by the Testcontainers Ryuk reaper at the end of the run,
 * which keeps the suite fast instead of paying a container startup per test class.
 *
 * <p>The image defaults to {@code postgres:17} and can be overridden with the
 * {@code pg.it.image} system property so CI can drive the version matrix
 * (PG 18/17/16/15/14, plus a PgBouncer job) against the same tests.
 *
 * <p>Setting {@code pg.it.host} skips Docker entirely and points the suite at an
 * already-running server instead: {@code pg.it.port} (5432), {@code pg.it.user}
 * ({@code postgres}), {@code pg.it.password} ({@code postgres}) and
 * {@code pg.it.database} ({@code postgres}) fill in the rest of the coordinates.
 * The special-purpose harnesses (TLS, PgBouncer, auth, unix socket) provision their
 * own containers and are skipped entirely when {@code pg.it.host} is set.
 *
 * <p>{@code pg.it.protocolVersion} re-runs the whole suite under a different requested protocol
 * version; see {@link #PROTOCOL_VERSION_PROPERTY}.
 */
public abstract class AbstractPostgresIT {

    /** System property selecting the PostgreSQL image; CI overrides it per matrix entry. */
    public static final String IMAGE_PROPERTY = "pg.it.image";

    /** System property pointing the suite at an external server instead of Testcontainers. */
    public static final String HOST_PROPERTY = "pg.it.host";

    /** External server port; read only when {@link #HOST_PROPERTY} is set. Defaults to 5432. */
    public static final String PORT_PROPERTY = "pg.it.port";

    /** External server user; read only when {@link #HOST_PROPERTY} is set. Defaults to postgres. */
    public static final String USER_PROPERTY = "pg.it.user";

    /** External server password; read only when {@link #HOST_PROPERTY} is set. Defaults to postgres. */
    public static final String PASSWORD_PROPERTY = "pg.it.password";

    /** External server database; read only when {@link #HOST_PROPERTY} is set. Defaults to postgres. */
    public static final String DATABASE_PROPERTY = "pg.it.database";

    /**
     * System property selecting the requested protocol version ({@code 3.0}, {@code 3.2},
     * {@code latest}) for every connection this harness builds; unset means the driver default
     * (3.0). ADR-0004 says CI exercises both the 3.0-default and the 3.2-latest paths -- this is
     * the knob that makes that true. Running the whole suite under {@code latest} is what has
     * value: on PG18 it proves 3.2 works end to end, and on every older matrix leg it proves the
     * {@code NegotiateProtocolVersion} downgrade actually lands us on a working 3.0 session.
     */
    public static final String PROTOCOL_VERSION_PROPERTY = "pg.it.protocolVersion";

    private static final String DEFAULT_IMAGE = "postgres:17";

    /**
     * The shared container, or null when {@code pg.it.host} selects an external server.
     * Held statically and never explicitly stopped: Testcontainers' Ryuk reaper removes
     * it once the JVM exits, and reusing one container across classes avoids a per-class
     * startup penalty.
     */
    private static final PostgreSQLContainer<?> POSTGRES = startSharedContainer();

    private static PostgreSQLContainer<?> startSharedContainer() {
        if (System.getProperty(HOST_PROPERTY) != null) {
            return null;
        }
        String image = System.getProperty(IMAGE_PROPERTY, DEFAULT_IMAGE);
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        container.start();
        return container;
    }

    /** Host of the server under test: the shared container's, or {@code pg.it.host}. */
    protected static String pgHost() {
        return POSTGRES != null ? POSTGRES.getHost() : System.getProperty(HOST_PROPERTY);
    }

    /** Port of the server under test: the container's mapped port, or {@code pg.it.port}. */
    protected static int pgPort() {
        return POSTGRES != null
                ? POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                : Integer.getInteger(PORT_PROPERTY, 5432);
    }

    /** User for the server under test: the container's, or {@code pg.it.user}. */
    protected static String pgUser() {
        return POSTGRES != null ? POSTGRES.getUsername() : System.getProperty(USER_PROPERTY, "postgres");
    }

    /** Password for the server under test: the container's, or {@code pg.it.password}. */
    protected static String pgPassword() {
        return POSTGRES != null ? POSTGRES.getPassword() : System.getProperty(PASSWORD_PROPERTY, "postgres");
    }

    /** Database on the server under test: the container's, or {@code pg.it.database}. */
    protected static String pgDatabase() {
        return POSTGRES != null ? POSTGRES.getDatabaseName() : System.getProperty(DATABASE_PROPERTY, "postgres");
    }

    /**
     * A connection config builder wired to the server under test: host, port, credentials,
     * and database from the shared container or the {@code pg.it.*} overrides. SSL is
     * disabled because the stock image serves plaintext; TLS behavior has its own dedicated
     * negative matrix (ADR-0003). Tests customize the returned builder and call
     * {@code build()}.
     */
    protected static PgConnectionConfig.Builder connectionConfig() {
        PgConnectionConfig.Builder builder = PgConnectionConfig.builder()
                .host(pgHost(), pgPort())
                .user(pgUser())
                .password(pgPassword())
                .database(pgDatabase())
                .sslMode(SslMode.DISABLE)
                // The stock image serves plaintext, and pre-14 servers store md5 passwords by
                // default (password_encryption only became scram-sha-256 in 14), so every
                // connection to an old image would otherwise be refused by the plaintext-credential
                // gate (N2.9). Opting in here is what a deployment on such a server does; the gate
                // itself is covered by Md5AuthIT and PlaintextCredentialGateTest.
                .allowUnencryptedPasswordAuth(true)
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
        ProtocolVersionPolicy policy = requestedProtocolVersion();
        return policy == null ? builder : builder.protocolVersionPolicy(policy);
    }

    /** The {@code pg.it.protocolVersion} override, or null to leave the driver default in place. */
    protected static ProtocolVersionPolicy requestedProtocolVersion() {
        String value = System.getProperty(PROTOCOL_VERSION_PROPERTY);
        return value == null || value.isBlank() ? null : ProtocolVersionPolicy.fromString(value.trim());
    }

    /** Cached result of {@link #serverVersion()}; null until first probed. */
    private static volatile ServerVersion serverVersion;

    /**
     * The container's PostgreSQL version, probed once over an ordinary plaintext connection.
     * Lets version-gated tests skip on older servers in the CI version matrix (for example
     * multiranges, which need PG14+) instead of failing, and lets the other IT harnesses
     * (TLS, PgBouncer) pick container options the server actually supports.
     */
    protected static ServerVersion serverVersion() {
        ServerVersion cached = serverVersion;
        if (cached == null) {
            try (PgConnection c = PgConnections.connect(connectionConfig().build())) {
                cached = c.capabilities().serverVersion();
            }
            serverVersion = cached;
        }
        return cached;
    }

    /** The container's PostgreSQL major version (for example 18, or 9 for pre-10 servers). */
    protected static int serverMajorVersion() {
        return serverVersion().major();
    }

    /** Whether the server is at least {@code major.minor}; the minor only matters pre-10. */
    protected static boolean serverAtLeast(int major, int minor) {
        return serverVersion().atLeast(major, minor);
    }

    /** Skips the calling test (JUnit assumption) when the server predates {@code major.minor}. */
    protected static void assumeServerAtLeast(String feature, int major, int minor) {
        Assumptions.assumeTrue(
                serverAtLeast(major, minor),
                feature + " needs PostgreSQL " + major + (minor > 0 ? "." + minor : "") + "+; server is "
                        + serverVersion().major() + "." + serverVersion().minor());
    }

    /** Skips the calling test (JUnit assumption) when the server predates major {@code major}. */
    protected static void assumeServerAtLeast(String feature, int major) {
        assumeServerAtLeast(feature, major, 0);
    }
}
