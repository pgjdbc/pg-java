package org.postgresql.client.jdbc.it;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import org.postgresql.client.jdbc.PgDriver;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for JDBC-layer integration tests against a real PostgreSQL via Testcontainers (N3.6).
 * These tests are named {@code *IT} and run only under the {@code integration-tests} Maven profile
 * (Failsafe), so a plain {@code mvn test} never touches Docker. One container is shared across every
 * {@code *IT} class in the JVM (Ryuk-reaped on exit), mirroring the core IT harness.
 *
 * <p>Setting {@code pg.it.host} skips Docker entirely and points the suite at an
 * already-running server instead: {@code pg.it.port} (5432), {@code pg.it.user}
 * ({@code postgres}), {@code pg.it.password} ({@code postgres}) and
 * {@code pg.it.database} ({@code postgres}) fill in the rest of the coordinates.
 *
 * <p>Unlike the core harness (which builds a {@code PgConnectionConfig}), this hands out a real
 * {@link Connection} through {@link DriverManager}/{@link PgDriver}, so the tests exercise the
 * {@code java.sql.*} surface end to end.
 */
public abstract class AbstractJdbcPostgresIT {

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

    static {
        // Ensure the driver registers with DriverManager even on the class path.
        try {
            Class.forName(PgDriver.class.getName());
        } catch (ClassNotFoundException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The shared container, or null when {@code pg.it.host} selects an external server. */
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

    /** The pg-java JDBC URL for the server under test. */
    protected static String jdbcUrl() {
        return "jdbc:postgresql://" + pgHost() + ":" + pgPort() + "/" + pgDatabase();
    }

    /** A fresh JDBC connection to the server under test via the pg-java driver. */
    protected static Connection connect() throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", pgUser());
        props.setProperty("password", pgPassword());
        props.setProperty("sslmode", "disable");
        // Pre-14 servers store md5 passwords by default, and the image serves plaintext, so the
        // plaintext-credential gate (N2.9) would refuse every connection to an old image. Opting in
        // is what such a deployment does; the gate is covered in core.
        props.setProperty("allowUnencryptedPasswordAuth", "true");
        return DriverManager.getConnection(jdbcUrl(), props);
    }

    /** Cached {@code major * 100 + minor} from {@link #serverVersionNum()}; 0 until probed. */
    private static volatile int serverVersionNum;

    /** The server's version as {@code major * 100 + minor}, probed once via DatabaseMetaData. */
    protected static int serverVersionNum() throws SQLException {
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
