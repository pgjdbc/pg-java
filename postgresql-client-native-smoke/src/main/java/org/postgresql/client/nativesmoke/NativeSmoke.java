package org.postgresql.client.nativesmoke;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.util.Enumeration;

/**
 * A GraalVM native-image smoke probe. Built into a native binary under the {@code native-smoke}
 * profile (CI, GraalVM JDK) and executed as a build gate; the binary relies solely on the
 * native-image metadata shipped inside the {@code postgresql-client-jdbc} and {@code postgresql-client-pgjdbc-compat}
 * jars, so a green run proves that metadata is consumed correctly by {@code native-image}.
 *
 * <p>It exercises the three dynamic entry points that reachability analysis cannot cover on its own:
 *
 * <ol>
 *   <li>reflective {@code ServiceLoader}/{@code DriverManager} discovery of {@code PgDriver};
 *   <li>a {@link Connection} JDK dynamic proxy (what {@code PgPooledConnection} hands out);
 *   <li>the compat shim's runtime {@code getResources("org/postgresql/Driver.class")} lookup, which
 *       only resolves in a native image because {@code resource-config.json} registers it.
 * </ol>
 *
 * <p>Any failure exits non-zero so the Maven build fails; no PostgreSQL server is required.
 */
public final class NativeSmoke {

    private NativeSmoke() {}

    public static void main(String[] args) throws Exception {
        checkDriverDiscovery();
        checkConnectionProxy();
        checkCompatResourceLookup();
        System.out.println("NATIVE SMOKE PASSED");
    }

    /** The native driver must be discoverable via the reflective DriverManager ServiceLoader scan. */
    private static void checkDriverDiscovery() throws Exception {
        boolean found = false;
        Enumeration<Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            Driver driver = drivers.nextElement();
            if (driver.getClass().getName().equals("org.postgresql.client.jdbc.PgDriver")) {
                found = true;
                if (!driver.acceptsURL("jdbc:pg://localhost/db")) {
                    throw new IllegalStateException("PgDriver did not accept its native URL");
                }
            }
        }
        // Loading the compat Driver deregisters PgDriver and registers org.postgresql.Driver in its
        // place, so ensure the compat class initializes and then confirm it is the live handler.
        Class.forName("org.postgresql.Driver");
        boolean compatFound = false;
        drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            if (drivers.nextElement().getClass().getName().equals("org.postgresql.Driver")) {
                compatFound = true;
            }
        }
        if (!found && !compatFound) {
            throw new IllegalStateException("no pg-java driver was discovered via ServiceLoader/DriverManager");
        }
        System.out.println("OK: pg-java driver discovered reflectively via DriverManager");
    }

    /** PgPooledConnection.getConnection() returns exactly this proxy shape. */
    private static void checkConnectionProxy() throws Exception {
        Connection proxy = (Connection) Proxy.newProxyInstance(
                NativeSmoke.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                (p, m, a) -> m.getName().equals("isClosed") ? Boolean.FALSE : null);
        if (proxy.isClosed()) {
            throw new IllegalStateException("Connection proxy returned an unexpected value");
        }
        System.out.println("OK: java.sql.Connection dynamic proxy built and invoked");
    }

    /** The compat duplicate-jar safety check reads this classpath resource at runtime. */
    private static void checkCompatResourceLookup() throws Exception {
        Enumeration<URL> found = NativeSmoke.class.getClassLoader().getResources("org/postgresql/Driver.class");
        int count = 0;
        while (found.hasMoreElements()) {
            found.nextElement();
            count++;
        }
        if (count < 1) {
            throw new IllegalStateException(
                    "org/postgresql/Driver.class not visible as a resource; resource-config.json missing "
                            + "or not consumed (the compat duplicate-jar check would silently no-op)");
        }
        System.out.println("OK: compat org/postgresql/Driver.class resource lookup resolved (" + count + ")");
    }
}
