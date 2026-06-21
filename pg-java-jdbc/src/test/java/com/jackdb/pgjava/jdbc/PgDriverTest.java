package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class PgDriverTest {

    private final PgDriver driver = new PgDriver();

    @Test
    void acceptsPostgresUrls() {
        assertTrue(driver.acceptsURL("jdbc:postgresql://localhost/db"));
        assertTrue(driver.acceptsURL("jdbc:postgres://localhost/db"));
        assertTrue(driver.acceptsURL("jdbc:postgresql:db"));
    }

    @Test
    void rejectsOtherUrls() {
        assertFalse(driver.acceptsURL("jdbc:mysql://localhost/db"));
        assertFalse(driver.acceptsURL("jdbc:h2:mem:test"));
        assertFalse(driver.acceptsURL(null));
    }

    @Test
    void connectReturnsNullForForeignUrl() throws Exception {
        // The JDBC contract: a driver returns null (not an error) for a URL it does not accept.
        assertNull(driver.connect("jdbc:mysql://localhost/db", new Properties()));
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
