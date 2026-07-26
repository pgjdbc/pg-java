/**
 * The pg-java wire-protocol module: sans-I/O framing and message codecs for the
 * PostgreSQL frontend/backend protocol.
 *
 * <p>Dependency-free by design (ADR-0002): it requires only {@code java.base}. The
 * core driver module reads from these exported packages.
 */
module org.postgresql.client.protocol {
    // Nullness annotations only. `static` so they are a compile-time requirement alone, and
    // `transitive` because they appear in exported signatures, so a reader of this API sees them:
    // JSpecify's annotations are CLASS-retention, so this module still has zero runtime
    // dependencies (ADR-0002, docs/dependencies.md).
    requires static transitive org.jspecify;

    exports org.postgresql.client.protocol;
    exports org.postgresql.client.protocol.buffer;
    exports org.postgresql.client.protocol.framing;
    exports org.postgresql.client.protocol.message;
}
