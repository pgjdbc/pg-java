/**
 * The pg-java JDBC module: {@code java.sql} implemented on top of the core driver (C23.14).
 *
 * <p>Depends on {@code java.sql} and the core and protocol modules (ADR-0002: strict layering,
 * jdbc -> core -> protocol). The {@link java.sql.Driver} is published as a service so it is
 * discovered by {@link java.sql.DriverManager} via {@code ServiceLoader}.
 */
module com.jackdb.pgjava.jdbc {
    requires transitive java.sql;
    requires transitive com.jackdb.pgjava.core;
    requires com.jackdb.pgjava.protocol;

    exports com.jackdb.pgjava.jdbc;
    exports com.jackdb.pgjava.jdbc.batch;

    provides java.sql.Driver with
            com.jackdb.pgjava.jdbc.PgDriver;
}
