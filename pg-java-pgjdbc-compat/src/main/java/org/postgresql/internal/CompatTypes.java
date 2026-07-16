package org.postgresql.internal;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.Oids;
import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.util.PGInterval;

/**
 * Registers the compat layer's {@code org.postgresql.*} type mappings onto a freshly opened connection,
 * so {@code getObject}/binding speak pgjdbc's value types (interval, the geometric types, money, ...)
 * rather than the pg-java core shapes. Each mapping overrides the built-in codec for its OID at connect
 * time, before any query runs (see {@link PGobjectCodec}). Types are added here incrementally.
 */
public final class CompatTypes {

    private CompatTypes() {}

    /**
     * Installs the type mappings on {@code connection} by unwrapping it to the core connection and
     * overriding the relevant codecs. A no-op if the connection does not expose a core connection.
     */
    public static void install(Connection connection) {
        CoreConnection core;
        try {
            if (!connection.isWrapperFor(CoreConnection.class)) {
                return;
            }
            core = connection.unwrap(CoreConnection.class);
        } catch (SQLException e) {
            return; // best effort: without the core connection the built-in shapes still work
        }
        core.registerCodecOverriding(new PGobjectCodec<>(PGInterval.class, Oids.INTERVAL, PGInterval::new));
    }
}
