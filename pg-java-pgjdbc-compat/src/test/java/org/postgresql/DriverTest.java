package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.jdbc.PgDriver;
import java.sql.DriverManager;
import java.util.Properties;
import org.junit.jupiter.api.Test;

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
    void translatesPropertyNamesAndDropsUnsupported() {
        Properties info = new Properties();
        info.setProperty("user", "bob");
        info.setProperty("ApplicationName", "myapp");
        info.setProperty("connectTimeout", "7");
        info.setProperty("prepareThreshold", "3");
        info.setProperty("socketTimeout", "30"); // not yet supported -> dropped
        info.setProperty("unknownThing", "x"); // unknown -> dropped

        Properties core = Driver.translateProperties(info);

        assertEquals("bob", core.getProperty("user"));
        assertEquals("myapp", core.getProperty("application_name"));
        assertEquals("7", core.getProperty("connect_timeout"));
        assertEquals("3", core.getProperty("prepareThreshold"));
        assertNull(core.getProperty("socketTimeout"));
        assertNull(core.getProperty("unknownThing"));
        assertEquals(4, core.size());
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
