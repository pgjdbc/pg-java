package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.SslMode;

// Mutates process-global state (the DriverManager registry), so it must not run concurrently with
// any other test (analysis-013 F14).
@Isolated
class PgDriverTest {

    private final PgDriver driver = new PgDriver();

    @Test
    void acceptsPostgresUrls() {
        assertTrue(driver.acceptsURL("jdbc:postgresql://localhost/db"));
        assertTrue(driver.acceptsURL("jdbc:postgres://localhost/db"));
        assertTrue(driver.acceptsURL("jdbc:postgresql:db"));
    }

    @Test
    void acceptsNativePgScheme() {
        // ADR-0015: jdbc:pg:// is the native driver's canonical scheme.
        assertTrue(driver.acceptsURL("jdbc:pg://localhost/db"));
        assertTrue(driver.acceptsURL("jdbc:pg:db"));
    }

    @Test
    void rejectsOtherUrls() {
        assertFalse(driver.acceptsURL("jdbc:mysql://localhost/db"));
        assertFalse(driver.acceptsURL("jdbc:h2:mem:test"));
        // jdbc:pgsql: (pgjdbc-ng) is not ours: the native scheme is exactly jdbc:pg:.
        assertFalse(driver.acceptsURL("jdbc:pgsql://localhost/db"));
        assertFalse(driver.acceptsURL(null));
    }

    @Test
    void connectReturnsNullForForeignUrl() throws Exception {
        // The JDBC contract: a driver returns null (not an error) for a URL it does not accept.
        assertNull(driver.connect("jdbc:mysql://localhost/db", new Properties()));
    }

    @Test
    void decideLegacyClaimByPolicy() {
        // ADR-0015: always claims regardless; never yields regardless; auto yields iff an incumbent is present.
        assertTrue(PgDriver.decideLegacyClaim(PgDriver.ClaimScheme.ALWAYS, true));
        assertTrue(PgDriver.decideLegacyClaim(PgDriver.ClaimScheme.ALWAYS, false));
        assertFalse(PgDriver.decideLegacyClaim(PgDriver.ClaimScheme.NEVER, true));
        assertFalse(PgDriver.decideLegacyClaim(PgDriver.ClaimScheme.NEVER, false));
        assertTrue(PgDriver.decideLegacyClaim(PgDriver.ClaimScheme.AUTO, false));
        assertFalse(PgDriver.decideLegacyClaim(PgDriver.ClaimScheme.AUTO, true));
    }

    @Test
    void claimSchemeParsingIsLenient() {
        assertEquals(PgDriver.ClaimScheme.AUTO, PgDriver.ClaimScheme.from(null));
        assertEquals(PgDriver.ClaimScheme.AUTO, PgDriver.ClaimScheme.from(""));
        assertEquals(PgDriver.ClaimScheme.AUTO, PgDriver.ClaimScheme.from("auto"));
        assertEquals(PgDriver.ClaimScheme.NEVER, PgDriver.ClaimScheme.from("NEVER"));
        assertEquals(PgDriver.ClaimScheme.ALWAYS, PgDriver.ClaimScheme.from(" Always "));
        assertEquals(PgDriver.ClaimScheme.AUTO, PgDriver.ClaimScheme.from("bogus"));
    }

    @Test
    void legacySchemePolicyViaUrlQuery() {
        // never/always are honored per-URL; the native scheme ignores the policy (always ours).
        assertFalse(driver.acceptsURL("jdbc:postgresql://h/db?claimPostgresqlScheme=never"));
        assertTrue(driver.acceptsURL("jdbc:postgresql://h/db?claimPostgresqlScheme=always"));
        assertTrue(driver.acceptsURL("jdbc:pg://h/db?claimPostgresqlScheme=never"));
    }

    @Test
    void autoYieldsLegacySchemeToRegisteredPgjdbc() throws Exception {
        // With an org.postgresql.Driver registered, auto yields the legacy scheme (evaluated per call).
        Driver stub = new org.postgresql.Driver();
        DriverManager.registerDriver(stub);
        try {
            assertFalse(driver.acceptsURL("jdbc:postgresql://h/db"), "auto yields to a registered pgjdbc");
            assertTrue(driver.acceptsURL("jdbc:pg://h/db"), "the native scheme is never yielded");
            assertTrue(
                    driver.acceptsURL("jdbc:postgresql://h/db?claimPostgresqlScheme=always"),
                    "always overrides the yield");
        } finally {
            DriverManager.deregisterDriver(stub);
        }
    }

    @Test
    void registerAndDeregisterRoundTrip() throws Exception {
        // Auto-registered at class load; register()/deregister() are idempotent-guarded (pgjdbc parity).
        assertTrue(PgDriver.isRegistered());
        PgDriver.deregister();
        assertFalse(PgDriver.isRegistered());
        assertThrows(IllegalStateException.class, PgDriver::deregister); // already deregistered
        PgDriver.register();
        assertTrue(PgDriver.isRegistered()); // restored for the rest of the suite
        assertThrows(IllegalStateException.class, PgDriver::register); // already registered
    }

    @Test
    void autoRegisterCanBeDisabled() {
        String saved = System.getProperty("postgresql.client.jdbc.autoRegister");
        try {
            System.setProperty("postgresql.client.jdbc.autoRegister", "false");
            assertFalse(PgDriver.autoRegisterEnabled());
            System.setProperty("postgresql.client.jdbc.autoRegister", "true");
            assertTrue(PgDriver.autoRegisterEnabled());
            System.clearProperty("postgresql.client.jdbc.autoRegister");
            assertTrue(PgDriver.autoRegisterEnabled()); // default: enabled
        } finally {
            if (saved == null) {
                System.clearProperty("postgresql.client.jdbc.autoRegister");
            } else {
                System.setProperty("postgresql.client.jdbc.autoRegister", saved);
            }
        }
    }

    @Test
    void customRewriterClassIsRefusedFromTheUrl() {
        // A class name is code to run; like authenticationPluginClassName it is taken only from
        // Properties. Both checks happen before any connection attempt.
        Properties info = new Properties();
        info.setProperty("user", "app");
        for (String property : new String[] {"rewriteBatchUsingArrays", "rewriteBatchUsingMultipleValues"}) {
            SQLException e = assertThrows(SQLException.class, () -> new PgDriver()
                    .connect("jdbc:postgresql://127.0.0.1:1/db?" + property + "=com.example.Rewriter", info));
            assertTrue(e.getMessage().contains("custom rewriter class"), e.getMessage());
        }
    }

    @Test
    void customRewriterClassIsStillAcceptedFromProperties() {
        Properties info = new Properties();
        info.setProperty("user", "app");
        info.setProperty("rewriteBatchUsingArrays", "java.lang.String");
        SQLException e = assertThrows(
                SQLException.class, () -> new PgDriver().connect("jdbc:postgresql://127.0.0.1:1/db", info));
        assertTrue(e.getMessage().contains("does not implement"), e.getMessage());
    }

    @Test
    void urlStillOutranksPropertiesOfTheSameName() throws SQLException {
        // Properties are appended to the URL query, where a repeated key's last value now wins;
        // the URL's own value must still be the one used.
        Properties info = new Properties();
        info.setProperty("user", "app");
        info.setProperty("sslmode", "disable");
        info.setProperty("application_name", "from-properties");
        PgConnectionConfig config =
                PgDriver.buildConfig("jdbc:postgresql://h/db?sslmode=require&application_name=from-url", info);
        assertEquals(SslMode.REQUIRE, config.sslMode());
        assertEquals("from-url", config.applicationName());
        assertEquals("app", config.user());
    }

    @Test
    void percentEncodedJdbcOnlyKeysAreRecognized() throws SQLException {
        // Core decodes keys, so an encoded JDBC-only key must be stripped and checked like the plain one.
        Properties info = new Properties();
        info.setProperty("user", "app");
        PgConnectionConfig config = PgDriver.buildConfig(
                "jdbc:postgresql://h/db?%61uthenticationPluginClassName=x&%63laimPostgresqlScheme=always", info);
        assertFalse(config.runtimeParameters().containsKey("authenticationPluginClassName"));
        assertFalse(config.runtimeParameters().containsKey("claimPostgresqlScheme"));

        SQLException e = assertThrows(SQLException.class, () -> new PgDriver()
                .connect("jdbc:postgresql://127.0.0.1:1/db?%72ewriteBatchUsingArrays=com.example.Rewriter", info));
        assertTrue(e.getMessage().contains("custom rewriter class"), e.getMessage());
    }

    @Test
    void reportsVersionAndCompliance() {
        assertEquals(0, driver.getMajorVersion());
        assertFalse(driver.jdbcCompliant());
    }

    @Test
    void exposesPropertyInfo() {
        DriverPropertyInfo[] info = driver.getPropertyInfo("jdbc:postgresql://localhost/db", new Properties());
        assertNotNull(info);
        assertTrue(info.length > 0);
    }

    @Test
    void registersWithDriverManager() throws Exception {
        Driver registered = DriverManager.getDriver("jdbc:postgresql://localhost:5432/db");
        assertTrue(registered instanceof PgDriver);
    }
}
