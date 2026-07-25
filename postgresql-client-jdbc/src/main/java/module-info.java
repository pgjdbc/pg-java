/**
 * The pg-java JDBC module: {@code java.sql} implemented on top of the core driver (C23.14).
 *
 * <p>Depends on {@code java.sql} and the core module (ADR-0002: strict layering,
 * jdbc -> core -> protocol). jdbc no longer {@code requires} the protocol module directly: its
 * source references only core types (built-in type OIDs come from {@link org.postgresql.client.core.Oids},
 * transaction state from {@code CoreConnection.inTransaction()}), and protocol remains readable
 * transitively through core where needed (N4.4 / analysis-006 F8). The {@link java.sql.Driver} is
 * published as a service so it is discovered by {@link java.sql.DriverManager} via
 * {@code ServiceLoader}.
 */
module org.postgresql.client.jdbc {
    requires transitive java.sql;
    requires transitive org.postgresql.client.core;
    requires org.slf4j;

    exports org.postgresql.client.jdbc;
    exports org.postgresql.client.jdbc.batch;

    provides java.sql.Driver with
            org.postgresql.client.jdbc.PgDriver;
}
