package org.postgresql.client.bench.db;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * A disposable, benchmark-tuned PostgreSQL server run in a Docker container via
 * Testcontainers <em>core</em> ({@link GenericContainer}). Used by the {@code --pg}
 * mode so the tool can spin up its own server and tear it down afterward instead
 * of requiring an external database.
 *
 * <p>We deliberately avoid the {@code testcontainers-postgresql} module: its JDBC
 * wait strategy needs a driver visible to the parent classloader, and this tool
 * never has one there (the driver is user-supplied at runtime). We instead wait on
 * the server's readiness log line, which needs no driver.
 *
 * <p>The container is discarded on {@link #close()}; Testcontainers' Ryuk sidecar
 * cleans it up even if this process crashes.
 */
public final class ManagedPostgres implements AutoCloseable {

    private static final int PG_PORT = 5432;

    /** The canonical benchmark tuning, matching scripts/pg-docker.sh. */
    private static final List<String> BASE_TUNING =
            List.of("fsync=off", "synchronous_commit=off", "full_page_writes=off", "shared_buffers=512MB");

    private final GenericContainer<?> container;
    private final String image;
    private final List<String> appliedSettings;

    /**
     * @param versionOrImage a bare version ({@code 16}, {@code 17.2}) resolved to
     *        {@code postgres:<v>}, or a full image reference (anything with
     *        {@code :} or {@code /}) used as-is.
     * @param user      value for {@code POSTGRES_USER}
     * @param password  value for {@code POSTGRES_PASSWORD}
     * @param extraConf additional {@code key=value} server settings, appended
     *        after the base tuning so user values win on conflict.
     */
    public ManagedPostgres(String versionOrImage, String user, String password, List<String> extraConf) {
        this.image = resolveImage(versionOrImage);

        this.appliedSettings = new ArrayList<>(BASE_TUNING);
        if (extraConf != null) {
            this.appliedSettings.addAll(extraConf);
        }

        List<String> command = new ArrayList<>();
        for (String setting : appliedSettings) {
            command.add("-c");
            command.add(setting);
        }

        this.container = new GenericContainer<>(DockerImageName.parse(image))
                .withEnv("POSTGRES_DB", "bench")
                .withEnv("POSTGRES_USER", user)
                .withEnv("POSTGRES_PASSWORD", password)
                .withExposedPorts(PG_PORT)
                .withCommand(command.toArray(new String[0]))
                // The line is logged twice (temp server during init, then the real
                // one); wait for the second so we connect to the ready server.
                .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2)
                        .withStartupTimeout(Duration.ofSeconds(120)));
    }

    /** Bare version -> postgres:&lt;v&gt;; anything with ':' or '/' is a full image ref. */
    static String resolveImage(String versionOrImage) {
        if (versionOrImage.contains(":") || versionOrImage.contains("/")) {
            return versionOrImage;
        }
        return "postgres:" + versionOrImage;
    }

    /** Pull (if needed) and start the container, blocking until it is ready. */
    public void start() {
        container.start();
    }

    /** The JDBC URL for the running container's mapped host port. */
    public String jdbcUrl() {
        // sslmode=disable: the container is a throwaway local server reached over a mapped
        // loopback port, so we opt out of TLS explicitly. This also silences the
        // unauthenticated-transport warning on every bench connection (disable is a
        // deliberate choice the driver does not warn about).
        return "jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(PG_PORT)
                + "/bench?sslmode=disable";
    }

    /** The resolved image reference (for env metadata). */
    public String image() {
        return image;
    }

    /** The applied {@code -c} settings as a space-joined string (for env metadata). */
    public String appliedServerArgs() {
        return String.join(" ", appliedSettings);
    }

    @Override
    public void close() {
        container.stop();
    }
}
