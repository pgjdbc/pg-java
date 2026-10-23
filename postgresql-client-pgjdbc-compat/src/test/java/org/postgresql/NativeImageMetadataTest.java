package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * Guards the GraalVM native-image metadata shipped for the pgjdbc-compat module against drift.
 *
 * <p>The compat shim's dynamic entry points are: the {@code org.postgresql.Driver} instantiated by
 * the {@code ServiceLoader}/{@code DriverManager} scan; the {@code getResources} lookup of
 * {@code org/postgresql/Driver.class} that powers the duplicate-jar safety check; and the vendor
 * JDK proxies over {@link Connection}+{@code PGConnection} and each {@link Statement} flavour
 * +{@code PGStatement}. The metadata under
 * {@code META-INF/native-image/org.postgresql/postgresql-client-pgjdbc-compat/} declares them. These tests
 * derive the expected names from the code and assert the shipped metadata still names them.
 */
class NativeImageMetadataTest {

    private static final String BASE = "/META-INF/native-image/org.postgresql/postgresql-client-pgjdbc-compat/";

    private static String readResource(String path) throws IOException {
        try (InputStream in = NativeImageMetadataTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing native-image metadata resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void reflectConfigNamesTheCompatDriver() throws Exception {
        String json = readResource(BASE + "reflect-config.json");
        assertTrue(json.contains(Driver.class.getName()), "reflect-config.json must name " + Driver.class.getName());
        assertTrue(
                Driver.class.getName().equals("org.postgresql.Driver"),
                "the compat driver must remain org.postgresql.Driver for pgjdbc source compatibility");
    }

    @Test
    void resourceConfigCoversTheDriverClassLookup() throws Exception {
        // Driver.driverClassResources(ClassLoader) enumerates this resource for the duplicate-jar check; a
        // native image only sees classpath resources that are explicitly registered.
        String json = readResource(BASE + "resource-config.json");
        assertTrue(
                json.contains("org/postgresql/Driver.class"),
                "resource-config.json must register org/postgresql/Driver.class");
        assertNotNull(
                Driver.class.getClassLoader().getResource("org/postgresql/Driver.class"),
                "org/postgresql/Driver.class must resolve as a classpath resource on the JVM");
    }

    @Test
    void proxyConfigDeclaresAllVendorProxies() throws Exception {
        String json = readResource(BASE + "proxy-config.json");
        // CompatConnections.wrap: Connection + PGConnection + the pgjdbc marker interfaces.
        assertTrue(
                json.contains(Connection.class.getName()) && json.contains(PGConnection.class.getName()),
                "proxy-config.json must declare the Connection + PGConnection vendor proxy");
        assertTrue(
                json.contains(org.postgresql.jdbc.PgConnection.class.getName())
                        && json.contains(org.postgresql.core.BaseConnection.class.getName()),
                "the connection proxy must declare all four interfaces CompatConnections.wrap uses");
        // CompatStatements.wrap: each of Statement / PreparedStatement / CallableStatement + PGStatement.
        assertTrue(json.contains(Statement.class.getName()), "must declare a Statement proxy");
        assertTrue(json.contains(PreparedStatement.class.getName()), "must declare a PreparedStatement proxy");
        assertTrue(json.contains(CallableStatement.class.getName()), "must declare a CallableStatement proxy");
        assertTrue(json.contains(PGStatement.class.getName()), "statement proxies must include PGStatement");
        assertTrue(
                json.contains(org.postgresql.jdbc.PgStatement.class.getName()),
                "statement proxies must include the pgjdbc marker interface");
        // PgResultSets.wrap: the ResultSet read-shape proxy and the metadata vendor-extension proxy.
        assertTrue(json.contains(java.sql.ResultSet.class.getName()), "must declare a ResultSet proxy");
        assertTrue(
                json.contains(java.sql.ResultSetMetaData.class.getName())
                        && json.contains(org.postgresql.PGResultSetMetaData.class.getName()),
                "the metadata proxy must declare both its interfaces");
    }

    /**
     * Every interface each proxy is built from has to appear in the same entry, not merely somewhere
     * in the file: native-image generates one proxy class per exact interface list, so a set that is
     * one interface short is silently absent at run time. The checks above are substring matches
     * over the whole document and cannot see that, which is how PGResultSetMetaData was first missed.
     */
    @Test
    void proxyConfigGroupsEachProxysInterfacesTogether() throws Exception {
        String json = readResource(BASE + "proxy-config.json");
        assertTrue(
                declaresProxy(
                        json,
                        Connection.class,
                        PGConnection.class,
                        org.postgresql.jdbc.PgConnection.class,
                        org.postgresql.core.BaseConnection.class),
                "the connection proxy's four interfaces must be one entry");
        for (Class<?> flavour : new Class<?>[] {Statement.class, PreparedStatement.class, CallableStatement.class}) {
            assertTrue(
                    declaresProxy(json, flavour, PGStatement.class, org.postgresql.jdbc.PgStatement.class),
                    flavour.getSimpleName() + "'s three interfaces must be one entry");
        }
        assertTrue(
                declaresProxy(json, java.sql.ResultSetMetaData.class, org.postgresql.PGResultSetMetaData.class),
                "the metadata proxy's two interfaces must be one entry");
    }

    /** Whether some entry's interface list names exactly {@code interfaces}, in order. */
    private static boolean declaresProxy(String json, Class<?>... interfaces) {
        StringBuilder expected = new StringBuilder("\"interfaces\": [");
        for (int i = 0; i < interfaces.length; i++) {
            expected.append(i == 0 ? "" : ",")
                    .append(" \"")
                    .append(interfaces[i].getName())
                    .append("\"");
        }
        expected.append(" ]");
        return normalizeWhitespace(json).contains(expected.toString());
    }

    private static String normalizeWhitespace(String json) {
        return json.replaceAll("\\s+", " ");
    }

    @Test
    void proxyConfigConditionsNameRealClasses() throws Exception {
        // The typeReachable conditions gate when native-image materializes each proxy; a stale class
        // name (e.g. after a rename) silently disables the proxy in the image. Resolve every named
        // class on the JVM to prove the conditions still point at real code.
        String json = readResource(BASE + "proxy-config.json");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"typeReachable\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(json);
        int conditions = 0;
        while (m.find()) {
            conditions++;
            String className = m.group(1);
            try {
                Class.forName(className, false, getClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new AssertionError("proxy-config.json condition names a nonexistent class: " + className, e);
            }
        }
        assertTrue(conditions > 0, "proxy-config.json must carry typeReachable conditions");
    }

    @Test
    void vendorProxyInterfaceSetsAreValidOnTheJvm() {
        // Prove the JDK accepts the declared interface combinations so native-image can materialize
        // the proxy classes; these mirror CompatConnections.wrap and CompatStatements.wrap exactly.
        Object connProxy = Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {
                    Connection.class,
                    PGConnection.class,
                    org.postgresql.jdbc.PgConnection.class,
                    org.postgresql.core.BaseConnection.class
                },
                (p, m, a) -> null);
        assertTrue(connProxy instanceof Connection && connProxy instanceof PGConnection);

        for (Class<?> stmt : new Class<?>[] {Statement.class, PreparedStatement.class, CallableStatement.class}) {
            Object stmtProxy = Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[] {stmt, PGStatement.class}, (p, m, a) -> null);
            assertTrue(
                    stmt.isInstance(stmtProxy) && stmtProxy instanceof PGStatement,
                    "proxy must implement " + stmt.getName() + " + PGStatement");
        }
    }
}
