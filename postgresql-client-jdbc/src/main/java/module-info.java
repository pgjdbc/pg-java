/**
 * The pg-java JDBC module: {@code java.sql} implemented on top of the core driver (C23.14).
 *
 * <p>Depends on {@code java.sql} and the core module (ADR-0002: strict layering,
 * jdbc -> core -> protocol). jdbc no longer {@code requires} the protocol module directly: its
 * source references only core types (built-in type OIDs come from {@link org.postgresql.client.core.Oids},
 * transaction state from {@code PgConnection.inTransaction()}), and protocol remains readable
 * transitively through core where needed (N4.4 / analysis-006 F8). The {@link java.sql.Driver} is
 * published as a service so it is discovered by {@link java.sql.DriverManager} via
 * {@code ServiceLoader}.
 */
// The qualified export below names a module built later in this reactor, so javac cannot resolve
// it while compiling jdbc. Benign and unavoidable, exactly as in core; every other module lint
// stays on.
@SuppressWarnings("module")
module org.postgresql.client.jdbc {
    requires transitive java.sql;
    requires transitive org.postgresql.client.core;
    requires org.slf4j;

    exports org.postgresql.client.jdbc;
    exports org.postgresql.client.jdbc.batch;

    // Friend, not public: the OID-to-java.sql.Types mapping, which the pgjdbc-compat layer needs to
    // answer TypeInfo. A qualified export keeps it off the published surface while leaving exactly
    // one copy of the table (ADR-0020 section 2, the same shape core uses for internal.jdbc).
    exports org.postgresql.client.jdbc.internal to
            org.postgresql.client.compat;

    provides java.sql.Driver with
            org.postgresql.client.jdbc.PgDriver;
}
