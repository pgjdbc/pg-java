package com.jackdb.pgjava.core.it;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.ServerVersion;
import com.jackdb.pgjava.core.SslMode;
import java.time.Duration;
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
 */
public abstract class AbstractPostgresIT {

    /** System property selecting the PostgreSQL image; CI overrides it per matrix entry. */
    public static final String IMAGE_PROPERTY = "pg.it.image";

    private static final String DEFAULT_IMAGE = "postgres:17";

    /**
     * The shared container. Held statically and never explicitly stopped: Testcontainers'
     * Ryuk reaper removes it once the JVM exits, and reusing one container across classes
     * avoids a per-class startup penalty.
     */
    protected static final PostgreSQLContainer<?> POSTGRES = startSharedContainer();

    private static PostgreSQLContainer<?> startSharedContainer() {
        String image = System.getProperty(IMAGE_PROPERTY, DEFAULT_IMAGE);
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        container.start();
        return container;
    }

    /**
     * A connection config builder wired to the shared container: host, mapped port,
     * credentials, and database from Testcontainers. SSL is disabled because the stock
     * image serves plaintext; TLS behavior has its own dedicated negative matrix (ADR-0003).
     * Tests customize the returned builder and call {@code build()}.
     */
    protected static PgConnectionConfig.Builder connectionConfig() {
        return PgConnectionConfig.builder()
                .host(POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT))
                .user(POSTGRES.getUsername())
                .password(POSTGRES.getPassword())
                .database(POSTGRES.getDatabaseName())
                .sslMode(SslMode.DISABLE)
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
    }

    /** Cached result of {@link #serverMajorVersion()}; 0 until first probed. */
    private static volatile int serverMajor;

    /**
     * The container's PostgreSQL major version, probed once over an ordinary plaintext
     * connection. Lets version-gated tests skip on older servers in the CI version matrix
     * (for example multiranges, which need PG14+) instead of failing.
     */
    protected static int serverMajorVersion() {
        int cached = serverMajor;
        if (cached == 0) {
            try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
                cached = ServerVersion.parse(c.parameters().get("server_version"))
                        .major();
            }
            serverMajor = cached;
        }
        return cached;
    }
}
