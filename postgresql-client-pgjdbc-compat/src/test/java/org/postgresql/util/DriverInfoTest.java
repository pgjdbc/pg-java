package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.postgresql.Driver;

/**
 * {@link DriverInfo} exists so ported code can read the driver's identity without a connection. Its
 * whole contract is that those constants agree with what the driver reports elsewhere: pgjdbc's
 * {@code DatabaseMetaDataPropertiesTest} asserts {@code DRIVER_VERSION} equals
 * {@code DatabaseMetaData.getDriverVersion()}, which is the pairing worth pinning here (the
 * connection-side half is covered by the suite itself).
 */
class DriverInfoTest {

    @Test
    void versionConstantsTrackTheDriver() {
        Driver driver = new Driver();
        assertEquals(driver.getMajorVersion(), DriverInfo.MAJOR_VERSION);
        assertEquals(driver.getMinorVersion(), DriverInfo.MINOR_VERSION);
        assertEquals(driver.getMajorVersion() + "." + driver.getMinorVersion(), DriverInfo.DRIVER_VERSION);
    }

    /** The name pgjdbc-based dialect autodetection matches on; changing it breaks that detection. */
    @Test
    void reportsThePgjdbcDriverName() {
        assertEquals("PostgreSQL JDBC Driver", DriverInfo.DRIVER_NAME);
        assertEquals("PostgreSQL JDBC Driver " + DriverInfo.DRIVER_VERSION, DriverInfo.DRIVER_FULL_NAME);
    }

    @Test
    void jdbcVersionSplitsIntoItsMajorAndMinor() {
        assertEquals(4, DriverInfo.JDBC_MAJOR_VERSION);
        assertEquals(3, DriverInfo.JDBC_MINOR_VERSION);
        assertEquals("4.3", DriverInfo.JDBC_VERSION);
    }
}
