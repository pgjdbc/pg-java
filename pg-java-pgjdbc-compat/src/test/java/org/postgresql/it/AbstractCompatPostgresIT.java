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
 */
public abstract class AbstractCompatPostgresIT {

    /** System property selecting the PostgreSQL image; CI overrides it per matrix entry. */
    public static final String IMAGE_PROPERTY = "pg.it.image";

    private static final String DEFAULT_IMAGE = "postgres:17";

    protected static final PostgreSQLContainer<?> POSTGRES = startSharedContainer();

    private static PostgreSQLContainer<?> startSharedContainer() {
        String image = System.getProperty(IMAGE_PROPERTY, DEFAULT_IMAGE);
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        container.start();
        return container;
    }

    /** A fresh connection to the shared container through the compat {@code org.postgresql.Driver}. */
    protected static Connection connect() throws SQLException {
        String url = "jdbc:postgresql://"
                + POSTGRES.getHost()
                + ":"
                + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                + "/"
                + POSTGRES.getDatabaseName();
        Properties props = new Properties();
        props.setProperty("user", POSTGRES.getUsername());
        props.setProperty("password", POSTGRES.getPassword());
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
