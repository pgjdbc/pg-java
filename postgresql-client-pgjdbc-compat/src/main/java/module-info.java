/**
 * The pgjdbc compatibility module: an {@code org.postgresql} surface layered atop the pg-java
 * JDBC driver, as a migration aid (not a certified drop-in).
 *
 * <p>It publishes {@code org.postgresql.Driver} as a {@link java.sql.Driver} service and
 * translates pgjdbc connection-property names into the spellings the pg-java JDBC driver and
 * core understand. The goal is that existing pgjdbc clients -- and eventually the pgjdbc test
 * suite, which references {@code org.postgresql.*} directly -- run largely unchanged; honest
 * parity against pgjdbc's own suite is tracked in {@code compat-suites/pgjdbc}.
 */
module org.postgresql.client.compat {
    requires transitive java.sql;
    requires transitive java.naming;
    requires transitive java.transaction.xa;
    // transitive: this module's own API exposes jdbc and core types (PSQLException carries
    // PgException, PGInterval converts to PgInterval, PGobject implements SqlLiteral), so a
    // consumer of the compat surface has to be able to read them.
    requires transitive org.postgresql.client.jdbc;
    requires org.slf4j;

    exports org.postgresql;
    exports org.postgresql.copy;
    exports org.postgresql.core;
    exports org.postgresql.ds;
    exports org.postgresql.ds.common;
    exports org.postgresql.geometric;
    exports org.postgresql.jdbc;
    exports org.postgresql.jdbc2.optional;
    exports org.postgresql.largeobject;
    exports org.postgresql.plugin;
    exports org.postgresql.util;
    exports org.postgresql.xa;

    provides java.sql.Driver with
            org.postgresql.Driver;
}
