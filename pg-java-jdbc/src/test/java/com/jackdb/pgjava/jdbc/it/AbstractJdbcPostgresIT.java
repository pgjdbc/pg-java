package com.jackdb.pgjava.jdbc.it;

import com.jackdb.pgjava.jdbc.PgDriver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for JDBC-layer integration tests against a real PostgreSQL via Testcontainers (N3.6).
 * These tests are named {@code *IT} and run only under the {@code integration-tests} Maven profile
 * (Failsafe), so a plain {@code mvn test} never touches Docker. One container is shared across every
 * {@code *IT} class in the JVM (Ryuk-reaped on exit), mirroring the core IT harness.
 *
 * <p>Unlike the core harness (which builds a {@code PgConnectionConfig}), this hands out a real
 * {@link Connection} through {@link DriverManager}/{@link PgDriver}, so the tests exercise the
 * {@code java.sql.*} surface end to end.
 */
public abstract class AbstractJdbcPostgresIT {

    /** System property selecting the PostgreSQL image; CI overrides it per matrix entry. */
    public static final String IMAGE_PROPERTY = "pg.it.image";

    private static final String DEFAULT_IMAGE = "postgres:17";

    static {
        // Ensure the driver registers with DriverManager even on the class path.
        try {
            Class.forName(PgDriver.class.getName());
        } catch (ClassNotFoundException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    protected static final PostgreSQLContainer<?> POSTGRES = startSharedContainer();

    private static PostgreSQLContainer<?> startSharedContainer() {
        String image = System.getProperty(IMAGE_PROPERTY, DEFAULT_IMAGE);
        PostgreSQLContainer<?> container =
                new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        container.start();
        return container;
    }

    /** The pg-java JDBC URL for the shared container. */
    protected static String jdbcUrl() {
        return "jdbc:postgresql://"
                + POSTGRES.getHost()
                + ":"
                + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                + "/"
                + POSTGRES.getDatabaseName();
    }

    /** A fresh JDBC connection to the shared container via the pg-java driver. */
    protected static Connection connect() throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", POSTGRES.getUsername());
        props.setProperty("password", POSTGRES.getPassword());
        props.setProperty("sslmode", "disable");
        return DriverManager.getConnection(jdbcUrl(), props);
    }
}
