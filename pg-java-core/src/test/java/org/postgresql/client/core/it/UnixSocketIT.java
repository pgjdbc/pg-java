package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Locale;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.SslMode;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Exercises the Unix-domain-socket connect path ({@code UnixSocketTransport}) end-to-end against a
 * real PostgreSQL (N1.18, ADR-0003). A host that starts with {@code /} is treated as a socket
 * directory ({@code PgConnections.isUnixSocket}) and the driver dials
 * {@code <dir>/.s.PGSQL.<port>} ({@code UnixSocketTransport.postgresSocketPath}), so the config
 * port must be the server's own port (5432 inside the container), not the mapped TCP port.
 *
 * <p>The server's socket directory ({@code /var/run/postgresql} in the stock image) is bind-mounted
 * to a host temp directory so the socket file is reachable from the test JVM. That only works when
 * the Docker daemon shares a kernel with this JVM: Docker Desktop (macOS/Windows) and remote
 * daemons cannot expose an AF_UNIX socket across the VM boundary, so the whole class is gated on
 * Linux plus the socket file actually appearing, and skips cleanly otherwise. The mounted directory
 * must be world-writable before startup because postgres in the container runs as a non-root uid
 * and creates the socket itself.
 *
 * <p>The class starts its own container (not the shared {@link AbstractPostgresIT} one) because the
 * bind mount must be configured before the container starts.
 */
@Timeout(120)
@DisabledIfSystemProperty(
        named = AbstractPostgresIT.HOST_PROPERTY,
        matches = ".*",
        disabledReason = "provisions its own container; pg.it.host targets an external server")
class UnixSocketIT {

    /** The server's own port inside the container; the socket file name is derived from it. */
    private static final int CONTAINER_PORT = PostgreSQLContainer.POSTGRESQL_PORT;

    private static PostgreSQLContainer<?> postgres;
    private static Path socketDir;

    @BeforeAll
    static void startContainerWithSocketBindMount() throws IOException {
        Assumptions.assumeTrue(
                System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("linux"),
                "unix-socket bind mounts need a Linux host sharing a kernel with the Docker daemon");

        // The container's postgres runs as a non-root uid and must create the socket file in the
        // mounted directory, so the host directory has to be world-writable BEFORE startup.
        socketDir = Files.createTempDirectory("pg-java-uds-it");
        Files.setPosixFilePermissions(socketDir, PosixFilePermissions.fromString("rwxrwxrwx"));

        String image = System.getProperty(AbstractPostgresIT.IMAGE_PROPERTY, "postgres:17");
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
        postgres.withFileSystemBind(socketDir.toString(), "/var/run/postgresql", BindMode.READ_WRITE);
        postgres.start();

        // Even on Linux the socket may never materialize (remote daemon, rootless oddities): wait
        // up to ~30s for it and skip -- not fail -- when it does not appear.
        Path socketFile = socketDir.resolve(".s.PGSQL." + CONTAINER_PORT);
        Assumptions.assumeTrue(
                waitForSocketFile(socketFile, Duration.ofSeconds(30)),
                "server unix socket never appeared at " + socketFile + "; Docker cannot bind-mount sockets here");
    }

    private static boolean waitForSocketFile(Path socketFile, Duration timeout) {
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadlineNanos) {
            if (Files.exists(socketFile)) {
                return true;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return Files.exists(socketFile);
    }

    @AfterAll
    static void stopContainer() {
        if (postgres != null) {
            postgres.stop();
        }
        if (socketDir != null) {
            // Best effort: the socket file is created by the container's postgres uid, but the
            // world-writable directory lets us unlink it.
            try {
                try (var entries = Files.list(socketDir)) {
                    entries.forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // leave it for the OS temp cleaner
                        }
                    });
                }
                Files.deleteIfExists(socketDir);
            } catch (IOException | UncheckedIOException ignored) {
                // leave it for the OS temp cleaner
            }
        }
    }

    /**
     * A config dialing the bind-mounted socket directory: the host is the HOST directory path and
     * the port is the server's in-container port (5432), from which the driver derives the socket
     * file name. Credentials come from the container.
     */
    private static PgConnectionConfig.Builder connectionConfig() {
        return PgConnectionConfig.builder()
                .host(socketDir.toString(), CONTAINER_PORT)
                .user(postgres.getUsername())
                .password(postgres.getPassword())
                .database(postgres.getDatabaseName())
                .sslMode(SslMode.DISABLE)
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30));
    }

    @Test
    void connectsOverUnixSocketAndRoundTrips() {
        try (CoreConnection connection =
                PgConnections.connect(connectionConfig().build())) {
            assertTrue(connection.isOpen(), "unix-socket connect should open the connection");
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
                assertFalse(rs.next(), "expected exactly one row");
            }
        }
    }

    @Test
    void defaultSslModeDoesNotBreakUnixSocketConnect() {
        // The unix-socket path branches before any TLS negotiation, so the default sslmode
        // (prefer) must connect exactly like disable rather than attempting an SSLRequest.
        PgConnectionConfig config = PgConnectionConfig.builder()
                .host(socketDir.toString(), CONTAINER_PORT)
                .user(postgres.getUsername())
                .password(postgres.getPassword())
                .database(postgres.getDatabaseName())
                .connectTimeout(Duration.ofSeconds(10))
                .socketTimeout(Duration.ofSeconds(30))
                .build();
        try (CoreConnection connection = PgConnections.connect(config)) {
            try (PgResultStream rs = connection.execute("SELECT 1")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }
}
