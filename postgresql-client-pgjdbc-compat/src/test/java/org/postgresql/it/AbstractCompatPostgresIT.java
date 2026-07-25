package org.postgresql.it;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.postgresql.Driver;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for pgjdbc-compat integration tests against a real PostgreSQL via Testcontainers
 * (N4.3). Connections are made through the compat {@link Driver} directly (both the native
 * {@code PgDriver} and the compat driver register with {@code DriverManager} for the same URL
 * prefix, so going through the class removes the ambiguity), which installs the vendor-extension
 * ring: the returned connection unwraps to {@link org.postgresql.PGConnection}.
 *
 * <p>Setting {@code pg.it.host} skips Docker entirely and points the suite at an
 * already-running server instead: {@code pg.it.port} (5432), {@code pg.it.user}
 * ({@code postgres}), {@code pg.it.password} ({@code postgres}) and
 * {@code pg.it.database} ({@code postgres}) fill in the rest of the coordinates.
 */
public abstract class AbstractCompatPostgresIT {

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

    private static final String DEFAULT_IMAGE = "postgres:17";

    /** The shared container, or null when {@code pg.it.host} selects an external server. */
    private static final PostgreSQLContainer<?> POSTGRES = startSharedContainer();

    private static PostgreSQLContainer<?> startSharedContainer() {
        if (System.getProperty(HOST_PROPERTY) != null) {
            return null;
        }
        String image = System.getProperty(IMAGE_PROPERTY, DEFAULT_IMAGE);
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        // Start the server with prepared transactions enabled so the XA two-phase commit path is actually
        // exercised (max_prepared_transactions defaults to 0). Keep Testcontainers' fsync=off speed-up.
        container.withCommand("postgres", "-c", "fsync=off", "-c", "max_prepared_transactions=10");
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

    /** A fresh connection to the server under test through the compat {@code org.postgresql.Driver}. */
    protected static Connection connect() throws SQLException {
        String url = "jdbc:postgresql://" + pgHost() + ":" + pgPort() + "/" + pgDatabase();
        Properties props = new Properties();
        props.setProperty("user", pgUser());
        props.setProperty("password", pgPassword());
        props.setProperty("sslmode", "disable");
        return new Driver().connect(url, props);
    }

    /** Cached {@code major * 100 + minor} from {@link #serverVersionNum()}; 0 until probed. */
    private static volatile int serverVersionNum;

    /** The server's version as {@code major * 100 + minor}, probed once via DatabaseMetaData. */
    private static int serverVersionNum() throws SQLException {
        int cached = serverVersionNum;
        if (cached == 0) {
            try (Connection c = connect()) {
                cached = c.getMetaData().getDatabaseMajorVersion() * 100
                        + c.getMetaData().getDatabaseMinorVersion();
            }
            serverVersionNum = cached;
        }
        return cached;
    }

    /** Skips the calling test (JUnit assumption) when the server predates {@code major.minor}. */
    protected static void assumeServerAtLeast(String feature, int major, int minor) throws SQLException {
        int version = serverVersionNum();
        org.junit.jupiter.api.Assumptions.assumeTrue(
                version >= major * 100 + minor,
                feature + " needs PostgreSQL " + major + (minor > 0 ? "." + minor : "") + "+; server is "
                        + (version / 100) + "." + (version % 100));
    }
}
