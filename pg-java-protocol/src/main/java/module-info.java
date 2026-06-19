/**
 * The pg-java wire-protocol module: sans-I/O framing and message codecs for the
 * PostgreSQL frontend/backend protocol.
 *
 * <p>Dependency-free by design (ADR-0002): it requires only {@code java.base}. The
 * core driver module reads from these exported packages.
 */
module com.jackdb.pgjava.protocol {
    exports com.jackdb.pgjava.protocol;
    exports com.jackdb.pgjava.protocol.buffer;
    exports com.jackdb.pgjava.protocol.framing;
    exports com.jackdb.pgjava.protocol.message;
}
