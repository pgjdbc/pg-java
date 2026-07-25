/**
 * The pg-java core driver module: connection lifecycle, authentication, TLS, the simple and
 * extended query protocols, the type system, and the PostgreSQL-native public API (C22.4).
 *
 * <p>Built on the protocol module and a minimal set of runtime dependencies (ADR-0002): the SLF4J
 * logging API and the ongres SCRAM client. The protocol module is {@code requires transitive}
 * because core's public API exposes protocol types (for example the cancellation key).
 */
module com.jackdb.pgjava.core {
    requires transitive org.postgresql.client.protocol;
    requires org.slf4j;
    requires com.ongres.scram.client;
    requires com.ongres.scram.common;

    exports com.jackdb.pgjava.core;
    exports com.jackdb.pgjava.core.auth;
    exports com.jackdb.pgjava.core.codec;
    exports com.jackdb.pgjava.core.transport;
}
