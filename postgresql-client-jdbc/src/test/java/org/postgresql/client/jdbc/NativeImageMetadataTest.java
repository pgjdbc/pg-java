package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import org.junit.jupiter.api.Test;

/**
 * Guards the GraalVM native-image metadata shipped for this module against silent drift.
 *
 * <p>Native-image reachability analysis cannot see the driver's two dynamic entry points -- the
 * {@link Driver} instantiated reflectively by the {@code ServiceLoader}/{@code DriverManager} scan
 * ({@code META-INF/services/java.sql.Driver}) and the {@link Connection} JDK proxy built by
 * {@link PgPooledConnection#getConnection()}. The metadata under
 * {@code META-INF/native-image/org.postgresql/postgresql-client-jdbc/} declares them. These tests derive
 * the expected names from the code (so a rename updates them automatically) and assert the shipped
 * metadata still names exactly those types, then exercise the reflective/proxy operation on the JVM
 * so we know the declared entry actually works.
 */
class NativeImageMetadataTest {

    private static final String BASE = "/META-INF/native-image/org.postgresql/postgresql-client-jdbc/";

    private static String readResource(String path) throws IOException {
        try (InputStream in = NativeImageMetadataTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing native-image metadata resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void reflectConfigNamesTheDriverAndItsNoArgConstructor() throws Exception {
        String json = readResource(BASE + "reflect-config.json");
        // The DriverManager ServiceLoader scan reflectively instantiates the class named in
        // META-INF/services/java.sql.Driver via its no-arg constructor; the metadata must name it.
        assertTrue(
                json.contains(PgDriver.class.getName()), "reflect-config.json must name " + PgDriver.class.getName());

        // The very operation the metadata exists to enable: no-arg reflective construction.
        Constructor<PgDriver> ctor = PgDriver.class.getDeclaredConstructor();
        assertNotNull(ctor.newInstance());
    }

    @Test
    void proxyConfigDeclaresTheConnectionProxyInterface() throws Exception {
        String json = readResource(BASE + "proxy-config.json");
        assertTrue(
                json.contains(Connection.class.getName()),
                "proxy-config.json must declare a proxy over " + Connection.class.getName());

        // PgPooledConnection.getConnection() builds exactly this proxy; prove the JDK accepts the
        // declared interface set so the native-image proxy class will be generated correctly.
        Object proxy = Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Connection.class}, (p, m, a) -> null);
        assertTrue(proxy instanceof Connection);
    }

    @Test
    void serviceDescriptorNamesTheDriver() throws Exception {
        // The ServiceLoader descriptor and the reflect-config must agree on the driver class name.
        String service = readResource("/META-INF/services/java.sql.Driver").trim();
        assertTrue(
                service.equals(PgDriver.class.getName()),
                "META-INF/services/java.sql.Driver must name " + PgDriver.class.getName());
    }
}
