package org.postgresql.util;

import org.postgresql.Driver;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.util.DriverInfo}: the driver's own name and
 * version as constants, which ported code and tooling read instead of going through
 * {@link java.sql.DatabaseMetaData}.
 *
 * <p>In pgjdbc this file is generated at build time from the Maven coordinates. Here the version is
 * read from the driver itself so the constants and {@code DatabaseMetaData.getDriverVersion()} cannot
 * drift apart -- they are the same numbers by construction, not two copies of a literal. That costs
 * these fields their compile-time-constant status, which only matters to code using them in a
 * {@code case} label or an annotation; nothing in pgjdbc's own suite does.
 *
 * <p>The name constants report pgjdbc's name rather than pg-java's, for the same reason
 * {@code getDriverName()} does: driver-name-based dialect autodetection (Flyway and similar tooling)
 * matches on this string, and a migration aid that fails that match is not doing its job.
 */
public final class DriverInfo {

    private DriverInfo() {}

    private static final Driver DRIVER = new Driver();

    /** Matches {@code DatabaseMetaData.getDriverName()}. */
    public static final String DRIVER_NAME = "PostgreSQL JDBC Driver";

    public static final String DRIVER_SHORT_NAME = "PgJDBC";

    public static final int MAJOR_VERSION = DRIVER.getMajorVersion();

    public static final int MINOR_VERSION = DRIVER.getMinorVersion();

    /**
     * Always 0: pg-java versions as {@code major.minor} and reports that pair from
     * {@code getDriverVersion()}, so there is no third component to report.
     */
    public static final int PATCH_VERSION = 0;

    /** Equal to {@code DatabaseMetaData.getDriverVersion()}, which is {@code major.minor}. */
    public static final String DRIVER_VERSION = MAJOR_VERSION + "." + MINOR_VERSION;

    public static final String DRIVER_FULL_NAME = DRIVER_NAME + " " + DRIVER_VERSION;

    /**
     * The JDBC specification the driver implements, matching the {@code getJDBCMajorVersion()} /
     * {@code getJDBCMinorVersion()} pair the native metadata reports. A literal rather than a
     * lookup: reading it would need a live connection, and these two are the same release.
     */
    public static final String JDBC_VERSION = "4.3";

    public static final int JDBC_MAJOR_VERSION = JDBC_VERSION.charAt(0) - '0';

    public static final int JDBC_MINOR_VERSION = JDBC_VERSION.charAt(2) - '0';
}
