package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.URL;
import java.sql.DriverManager;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.postgresql.client.jdbc.PgDriver;

class DriverTest {

    private final Driver driver = new Driver();

    @Test
    void acceptsPostgresqlUrls() {
        assertTrue(driver.acceptsURL("jdbc:postgresql://localhost/db"));
        assertTrue(driver.acceptsURL("JDBC:POSTGRESQL://localhost/db"));
    }

    @Test
    void rejectsForeignUrls() {
        assertFalse(driver.acceptsURL("jdbc:mysql://localhost/db"));
        assertFalse(driver.acceptsURL("jdbc:postgres://localhost/db")); // pgjdbc only accepts jdbc:postgresql:
        assertFalse(driver.acceptsURL(null));
    }

    @Test
    void failsFastOnDuplicatePostgresqlDriver() throws Exception {
        // ADR-0015: one definition (the shim) or none is fine; two means the real pgjdbc is co-present.
        URL a = URI.create("file:///a/org/postgresql/Driver.class").toURL();
        URL b = URI.create("file:///b/org/postgresql/Driver.class").toURL();
        assertDoesNotThrow(() -> Driver.requireSinglePostgresqlDriver(List.of()));
        assertDoesNotThrow(() -> Driver.requireSinglePostgresqlDriver(List.of(a)));
        IllegalStateException e =
                assertThrows(IllegalStateException.class, () -> Driver.requireSinglePostgresqlDriver(List.of(a, b)));
        assertTrue(e.getMessage().contains("remove one jar"));
    }

    @Test
    void translatesPropertyNamesAndDropsUnsupported() {
        Properties info = new Properties();
        info.setProperty("user", "bob");
        info.setProperty("ApplicationName", "myapp");
        info.setProperty("connectTimeout", "7");
        info.setProperty("prepareThreshold", "3");
        info.setProperty("socketTimeout", "30"); // now supported -> mapped
        info.setProperty("tcpKeepAlive", "true"); // recognized but unsupported -> dropped
        info.setProperty("unknownThing", "x"); // unknown -> dropped

        Properties core = Driver.translateProperties(info);

        assertEquals("bob", core.getProperty("user"));
        assertEquals("myapp", core.getProperty("application_name"));
        assertEquals("7", core.getProperty("connect_timeout"));
        assertEquals("3", core.getProperty("prepareThreshold"));
        assertEquals("30", core.getProperty("socketTimeout"));
        assertNull(core.getProperty("tcpKeepAlive"));
        assertNull(core.getProperty("unknownThing"));
        assertEquals(5, core.size());
    }

    @Test
    void translatesPropertyValues() {
        Properties info = new Properties();
        info.setProperty("preferQueryMode", "extendedForPrepared");
        info.setProperty("autosave", "conservative");
        info.setProperty("protocolVersion", "3");

        Properties core = Driver.translateProperties(info);

        assertEquals("extended-for-prepared", core.getProperty("preferQueryMode"));
        assertEquals("always", core.getProperty("autosave"));
        assertEquals("3.0", core.getProperty("protocolVersion"));
    }

    @Test
    void reWriteBatchedInsertsMapsToRewriteBatchUsingMultipleValues() {
        // pgjdbc's boolean batch-rewrite knob maps to pg-java's faithful multi-values rewrite (ADR-0016),
        // so a drop-in app that sets reWriteBatchedInserts=true gets pgjdbc's actual batch path.
        Properties on = new Properties();
        on.setProperty("reWriteBatchedInserts", "true");
        assertEquals("on", Driver.translateProperties(on).getProperty("rewriteBatchUsingMultipleValues"));
        assertNull(Driver.translateProperties(on).getProperty("reWriteBatchedInserts"));
        // The array rewrite is opt-in via its native property, not this compat mapping.
        assertNull(Driver.translateProperties(on).getProperty("rewriteBatchUsingArrays"));

        Properties off = new Properties();
        off.setProperty("reWriteBatchedInserts", "false");
        assertEquals("off", Driver.translateProperties(off).getProperty("rewriteBatchUsingMultipleValues"));
    }

    @Test
    void rewriteBatchUsingArraysPassesThroughUnderItsNativeName() {
        // The array rewrite (ADR-0014) is opt-in through the compat driver under its native name;
        // the name and value pass through untranslated, via Properties and the URL alike.
        Properties info = new Properties();
        info.setProperty("rewriteBatchUsingArrays", "on");
        assertEquals("on", Driver.translateProperties(info).getProperty("rewriteBatchUsingArrays"));

        assertEquals(
                "jdbc:postgresql://localhost:5432/bench?rewriteBatchUsingArrays=v1",
                Driver.translateUrl("jdbc:postgresql://localhost:5432/bench?rewriteBatchUsingArrays=v1"));
    }

    @Test
    void currentSchemaFoldsIntoOptions() {
        Properties info = new Properties();
        info.setProperty("currentSchema", "myschema");

        Properties core = Driver.translateProperties(info);

        assertEquals("-c search_path=myschema", core.getProperty("options"));
        assertNull(core.getProperty("currentSchema"));
    }

    @Test
    void currentSchemaMergesWithExplicitOptions() {
        Properties info = new Properties();
        info.setProperty("options", "-c statement_timeout=1000");
        info.setProperty("currentSchema", "app");

        Properties core = Driver.translateProperties(info);

        assertEquals("-c statement_timeout=1000 -c search_path=app", core.getProperty("options"));
    }

    @Test
    void readOnlyIsNotForwardedAsACoreParameter() {
        Properties info = new Properties();
        info.setProperty("readOnly", "true");

        // readOnly is emulated post-connect, never forwarded to core's parser.
        assertEquals(0, Driver.translateProperties(info).size());
    }

    @Test
    void nullPropertiesTranslateToEmpty() {
        assertEquals(0, Driver.translateProperties(null).size());
    }

    @Test
    void translatesUrlQueryNamesAndPreservesBase() {
        String translated =
                Driver.translateUrl("jdbc:postgresql://h:5432/db?ApplicationName=app&connectTimeout=7&bogus=x");
        assertEquals("jdbc:postgresql://h:5432/db?application_name=app&connect_timeout=7", translated);
    }

    @Test
    void translatesUrlValuesAndFoldsCurrentSchema() {
        String translated = Driver.translateUrl("jdbc:postgresql://h/db?preferQueryMode=extendedForPrepared");
        assertEquals("jdbc:postgresql://h/db?preferQueryMode=extended-for-prepared", translated);
    }

    @Test
    void urlWithoutQueryIsUnchanged() {
        assertEquals("jdbc:postgresql://h/db", Driver.translateUrl("jdbc:postgresql://h/db"));
    }

    @Test
    void registersItselfAndSupplantsNativeDriver() throws Exception {
        // Loading this class (already referenced above) deregisters the native PgDriver and
        // registers the compatibility driver as the sole handler for jdbc:postgresql URLs.
        assertInstanceOf(Driver.class, DriverManager.getDriver("jdbc:postgresql://localhost/db"));
        boolean nativeRegistered = DriverManager.drivers().anyMatch(d -> d instanceof PgDriver);
        assertFalse(nativeRegistered, "native PgDriver should be deregistered by the compat driver");
    }
}
