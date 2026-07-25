package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Driver-identification metadata (N4.2). These methods do not touch the connection, so a null one is
 * fine; this class covers only that constant/shape surface. The hand-written catalog queries are
 * covered end-to-end against a real server by {@code DatabaseMetaDataCatalogIT} (N1.18).
 */
class PgDatabaseMetaDataTest {

    private final PgDatabaseMetaData md = new PgDatabaseMetaData(null);

    @Test
    void driverNameMatchesPgjdbcForDialectAutodetection() {
        assertEquals("PostgreSQL JDBC Driver", md.getDriverName());
    }

    @Test
    void databaseProductNameIsPostgreSql() {
        assertEquals("PostgreSQL", md.getDatabaseProductName());
    }

    @Test
    void driverVersionReflectsMajorMinor() {
        assertEquals(0, md.getDriverMajorVersion());
        assertEquals(1, md.getDriverMinorVersion());
        assertEquals("0.1", md.getDriverVersion());
    }
}
