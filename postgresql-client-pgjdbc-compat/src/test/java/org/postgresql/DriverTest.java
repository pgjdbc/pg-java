package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.postgresql.client.jdbc.PgDriver;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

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
    void translatesPropertyNamesAndDropsUnsupported() throws Exception {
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
    void gssEncModeRequireIsRefusedRatherThanDropped() throws Exception {
        // Every other unsupported property degrades to a warning, because dropping it cannot make
        // the connection weaker. gssEncMode=require can: ignoring it yields a connection with no
        // GSSAPI encryption under a setting that demanded it, so it must fail closed.
        Properties info = new Properties();
        info.setProperty("user", "bob");
        info.setProperty("gssEncMode", "require");

        PSQLException e = assertThrows(PSQLException.class, () -> Driver.translateProperties(info));
        assertTrue(e.getMessage().contains("gssEncMode=require"), e.getMessage());
        assertEquals(PSQLState.CONNECTION_REJECTED.getState(), e.getSQLState());

        assertThrows(PSQLException.class, () -> Driver.translateUrl("jdbc:postgresql://h/db?gssEncMode=require"));
    }

    @Test
    void serviceIsRefusedRatherThanDropped() throws Exception {
        Properties info = new Properties();
        info.setProperty("user", "bob");
        info.setProperty("service", "prod");

        PSQLException e = assertThrows(PSQLException.class, () -> Driver.translateProperties(info));
        assertTrue(e.getMessage().contains("service=prod"), e.getMessage());
        assertEquals(PSQLState.CONNECTION_REJECTED.getState(), e.getSQLState());

        assertThrows(PSQLException.class, () -> Driver.translateUrl("jdbc:postgresql://h/db?service=prod"));
    }

    @Test
    void ignoreEnvironmentDefaultsOnForCompat() throws Exception {
        // pgjdbc reads no PG* environment, so its drop-in must not either: inheriting PGSSLMODE or
        // PGSSLROOTCERT would change a connection's security on a jar swap. connect() sets the
        // property; the mapping declares the default so getPropertyInfo reports it too.
        assertEquals("true", PgPropertyMappings.get("ignoreEnvironment").defaultValue());
        assertEquals(
                PgPropertyMappings.Support.MAPPED,
                PgPropertyMappings.get("ignoreEnvironment").support(),
                "the property must survive translation, not be dropped as unknown");
    }

    @Test
    void anExplicitIgnoreEnvironmentSurvivesTranslation() throws Exception {
        // An application that deliberately wants the libpq behavior can ask for it back.
        Properties info = new Properties();
        info.setProperty("ignoreEnvironment", "false");
        assertEquals("false", Driver.translateProperties(info).getProperty("ignoreEnvironment"));

        assertEquals(
                "jdbc:postgresql://h/db?ignoreEnvironment=false",
                Driver.translateUrl("jdbc:postgresql://h/db?ignoreEnvironment=false"));
    }

    @Test
    void gssEncModePreferIsStillDropped() throws Exception {
        // prefer/disable state a preference, not a requirement: the warn-and-drop path still applies.
        Properties info = new Properties();
        info.setProperty("user", "bob");
        info.setProperty("gssEncMode", "prefer");

        Properties core = Driver.translateProperties(info);
        assertNull(core.getProperty("gssEncMode"));
        assertEquals("bob", core.getProperty("user"));
    }

    @Test
    void translatesPropertyValues() throws Exception {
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
    void reWriteBatchedInsertsMapsToRewriteBatchUsingMultipleValues() throws Exception {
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
    void rewriteBatchUsingArraysPassesThroughUnderItsNativeName() throws Exception {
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
    void currentSchemaIsSentAsSearchPath() throws Exception {
        Properties info = new Properties();
        info.setProperty("currentSchema", "myschema");

        Properties core = Driver.translateProperties(info);

        assertEquals("myschema", core.getProperty("search_path"));
        assertNull(core.getProperty("currentSchema"));
        assertNull(core.getProperty("options"));
    }

    @Test
    void currentSchemaCannotSmuggleOptions() throws Exception {
        // Folded into options, the server split the value on whitespace and applied each -c.
        Properties info = new Properties();
        info.setProperty("options", "-c statement_timeout=1000");
        info.setProperty("currentSchema", "public -c work_mem=1GB");

        Properties core = Driver.translateProperties(info);

        assertEquals("-c statement_timeout=1000", core.getProperty("options"));
        assertEquals("public -c work_mem=1GB", core.getProperty("search_path"));
    }

    @Test
    void readOnlyIsNotForwardedAsACoreParameter() throws Exception {
        Properties info = new Properties();
        info.setProperty("readOnly", "true");

        // readOnly is emulated post-connect, never forwarded to core's parser.
        assertEquals(0, Driver.translateProperties(info).size());
    }

    @Test
    void nullPropertiesTranslateToEmpty() throws Exception {
        assertEquals(0, Driver.translateProperties(null).size());
    }

    @Test
    void translatesUrlQueryNamesAndPreservesBase() throws Exception {
        String translated =
                Driver.translateUrl("jdbc:postgresql://h:5432/db?ApplicationName=app&connectTimeout=7&bogus=x");
        assertEquals("jdbc:postgresql://h:5432/db?application_name=app&connect_timeout=7", translated);
    }

    @Test
    void translatesUrlValues() throws Exception {
        String translated = Driver.translateUrl("jdbc:postgresql://h/db?preferQueryMode=extendedForPrepared");
        assertEquals("jdbc:postgresql://h/db?preferQueryMode=extended-for-prepared", translated);
    }

    @Test
    void repeatedUrlKeysResolveTheSameWayForTranslationAndEmulation() throws Exception {
        // readOnly is emulated from the raw URL while sslmode goes through the translation; a
        // repeated key has to mean the same thing to both, and that is the last value.
        String url = "jdbc:postgresql://h/db?readOnly=false&sslmode=disable&readOnly=true&sslmode=require";
        assertEquals("true", Driver.rawProperty(url, null, "readOnly"));
        assertEquals("require", Driver.rawProperty(url, null, "sslmode"));
        assertEquals("jdbc:postgresql://h/db?sslmode=require", Driver.translateUrl(url));
    }

    @Test
    void dataSourceUrlValuesKeepTheirSpaces() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setOptions("-c statement_timeout=5s");
        ds.setApplicationName("a+b c");

        Properties parsed = Driver.parseURL(Driver.translateUrl(ds.getUrl()), null);

        assertEquals("-c statement_timeout=5s", parsed.getProperty("options"));
        assertEquals("a+b c", parsed.getProperty("application_name"));
    }

    @Test
    void percentEncodedKeysAreDecoded() throws Exception {
        String url = "jdbc:postgresql://h/db?%73slmode=require&%72eadOnly=true";
        assertEquals("jdbc:postgresql://h/db?sslmode=require", Driver.translateUrl(url));
        assertEquals("true", Driver.rawProperty(url, null, "readOnly"));
    }

    @Test
    void logServerErrorDetailIsEmulatedNotDropped() throws Exception {
        // The compat driver honors it (ServerErrorRedaction), so it must not be classed unsupported,
        // which warned on every use, and must not be forwarded to core as a startup parameter.
        assertEquals(
                PgPropertyMappings.Support.EMULATED,
                PgPropertyMappings.get("logServerErrorDetail").support());
        Properties info = new Properties();
        info.setProperty("logServerErrorDetail", "false");
        assertEquals(0, Driver.translateProperties(info).size());
        assertTrue(Arrays.stream(new Driver().getPropertyInfo("jdbc:postgresql://h/db", null))
                .anyMatch(p -> p.name.equals("logServerErrorDetail")));
    }

    @Test
    void anUnreadableClasspathIsReportedNotTakenAsClean() {
        // An IOException from getResources used to read as "no duplicate", skipping the check silently.
        ClassLoader failing = new ClassLoader(null) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                throw new IOException("unreadable classpath entry");
            }
        };
        assertTrue(Driver.driverClassResources(failing).isEmpty());
        assertTrue(Driver.driverClassResources(Driver.class.getClassLoader())
                        .orElseThrow()
                        .size()
                >= 1);
    }

    @Test
    void urlWithoutQueryIsUnchanged() throws Exception {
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
