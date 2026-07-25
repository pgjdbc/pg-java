package org.postgresql.ds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Connection-free bean/wrapper tests for the pgjdbc-compatible {@link PGSimpleDataSource} (N4.3).
 * Obtaining an actual connection needs a live server and is covered by the JDBC integration suite.
 */
class PGSimpleDataSourceTest {

    @Test
    void beanPropertiesRoundTrip() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setServerName("db.example.com");
        ds.setPortNumber(6543);
        ds.setDatabaseName("app");
        ds.setUser("scott");
        ds.setApplicationName("orders");

        assertEquals("db.example.com", ds.getServerName());
        assertEquals(6543, ds.getPortNumber());
        assertEquals("app", ds.getDatabaseName());
        assertEquals("scott", ds.getUser());
        assertEquals("orders", ds.getApplicationName());
    }

    @Test
    void urlRoundTrips() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl("jdbc:postgresql://localhost:5432/app");
        assertEquals("jdbc:postgresql://localhost:5432/app", ds.getUrl());
    }

    @Test
    void wrapperContract() throws Exception {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        assertTrue(ds.isWrapperFor(DataSource.class));
        assertSame(ds, ds.unwrap(DataSource.class));
        assertFalse(ds.isWrapperFor(String.class));
    }
}
