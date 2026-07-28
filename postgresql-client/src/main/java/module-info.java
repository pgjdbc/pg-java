/**
 * The pg-java core driver module: connection lifecycle, authentication, TLS, the simple and
 * extended query protocols, the type system, and the PostgreSQL-native public API (C22.4).
 *
 * <p>Built on the protocol module and a minimal set of runtime dependencies (ADR-0002): the SLF4J
 * logging API and the ongres SCRAM client. The protocol module is {@code requires transitive}
 * because the codec and authenticator SPIs are extension points for reading and writing wire bytes,
 * so their signatures name protocol types (ADR-0020). Exactly which types may do so is pinned by
 * {@code ProtocolTypeExposureTest}; the set is not meant to grow.
 */
// The qualified export below names a module built later in this reactor, so javac cannot
// resolve it while compiling core. Benign and unavoidable; every other module lint stays on.
@SuppressWarnings("module")
module org.postgresql.client.core {
    requires transitive org.postgresql.client.protocol;
    // Nullness annotations: `static` (compile-time only, CLASS retention) and `transitive`
    // because they appear in exported signatures (docs/dependencies.md).
    requires static transitive org.jspecify;
    requires org.slf4j;
    requires com.ongres.scram.client;
    requires com.ongres.scram.common;

    // Only the Stable and Experimental surface is exported (ADR-0020); docs/api-surface.md is the
    // enumerated membership and ApiSurfaceManifestTest enforces it. org.postgresql.client.core.internal
    // is deliberately absent: JPMS, not documentation, is what keeps it unreachable.
    exports org.postgresql.client.core;
    exports org.postgresql.client.core.auth;
    exports org.postgresql.client.core.codec;
    exports org.postgresql.client.core.transport;

    // Friend, not public (ADR-0020 section 2): internals the in-repo JDBC adapter and pgjdbc-compat
    // layer legitimately need and nobody else may bind. A qualified export says that precisely,
    // where an unqualified one would hand them to every consumer.
    exports org.postgresql.client.core.internal.jdbc to
            org.postgresql.client.jdbc,
            org.postgresql.client.compat;
}
