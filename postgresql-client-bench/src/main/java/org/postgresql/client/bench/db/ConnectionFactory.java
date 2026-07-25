package org.postgresql.client.bench.db;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.ServiceLoader;

/**
 * Builds JDBC {@link Connection}s from a URL plus connection properties.
 *
 * <p>The JDBC driver is never bundled with this tool. It is supplied externally
 * either on the classpath (then {@link DriverManager} finds it) or via one or
 * more paths given with {@code --driver-jar}, which we load through a
 * {@link URLClassLoader} because {@code java -jar} ignores {@code -cp}. Multiple
 * jars (e.g. a driver plus its dependencies) may be separated by the platform
 * path separator ({@code :} on Unix, {@code ;} on Windows) or a comma.
 */
public final class ConnectionFactory {

    private final String url;
    private final Properties properties;
    private Driver driver; // non-null when loaded from an external jar

    private ConnectionFactory(String url, Properties properties, Driver driver) {
        this.url = url;
        this.properties = properties;
        this.driver = driver;
    }

    /**
     * Create a factory, resolving the driver eagerly so configuration errors
     * surface before the benchmark starts.
     *
     * @param url         JDBC URL (required)
     * @param properties  connection properties (user, password, passthrough)
     * @param driverJars  optional path(s) to driver jar(s) to load dynamically,
     *                    separated by the platform path separator or a comma
     * @param driverClass optional explicit driver class name
     */
    public static ConnectionFactory create(String url, Properties properties, String driverJars, String driverClass) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("A JDBC --url is required");
        }

        Driver loaded = null;
        if (driverJars != null && !driverJars.isBlank()) {
            loaded = loadDriverFromJars(driverJars, driverClass);
        } else if (driverClass != null && !driverClass.isBlank()) {
            // Driver expected on the classpath; force registration.
            try {
                Class.forName(driverClass);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("Driver class not found on classpath: " + driverClass, e);
            }
        }
        return new ConnectionFactory(url, properties, loaded);
    }

    private static Driver loadDriverFromJars(String jarPaths, String driverClass) {
        URL[] urls = resolveJarUrls(jarPaths);
        try {
            // Parent is the system loader so JDBC/SQL API classes resolve normally.
            URLClassLoader loader = new URLClassLoader(urls, ConnectionFactory.class.getClassLoader());

            if (driverClass != null && !driverClass.isBlank()) {
                Class<?> clazz = Class.forName(driverClass, true, loader);
                return (Driver) clazz.getDeclaredConstructor().newInstance();
            }

            // No explicit class: discover via the JDBC ServiceLoader mechanism.
            ServiceLoader<Driver> drivers = ServiceLoader.load(Driver.class, loader);
            for (Driver d : drivers) {
                return d;
            }
            throw new IllegalStateException(
                    "No java.sql.Driver found in --driver-jar: " + jarPaths + " (try --driver-class)");
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load driver from " + jarPaths, e);
        }
    }

    /** Split a path-separator- or comma-separated list of jar paths into URLs. */
    private static URL[] resolveJarUrls(String jarPaths) {
        List<URL> urls = new ArrayList<>();
        for (String part : jarPaths.split("[" + File.pathSeparator + ",]")) {
            String path = part.trim();
            if (path.isEmpty()) {
                continue;
            }
            File jar = new File(path);
            if (!jar.isFile()) {
                throw new IllegalArgumentException("--driver-jar not found: " + path);
            }
            try {
                urls.add(jar.toURI().toURL());
            } catch (Exception e) {
                throw new IllegalArgumentException("invalid --driver-jar path: " + path, e);
            }
        }
        if (urls.isEmpty()) {
            throw new IllegalArgumentException("--driver-jar listed no usable jars: " + jarPaths);
        }
        return urls.toArray(new URL[0]);
    }

    /** Open a new physical connection. */
    public Connection open() throws SQLException {
        if (driver != null) {
            Connection c = driver.connect(url, properties);
            if (c == null) {
                throw new SQLException("Loaded driver did not accept URL: " + url);
            }
            return c;
        }
        return DriverManager.getConnection(url, properties);
    }

    public String url() {
        return url;
    }
}
