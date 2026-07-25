package org.postgresql.client.compat.internal;

import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.Oids;
import org.postgresql.geometric.PGbox;
import org.postgresql.geometric.PGcircle;
import org.postgresql.geometric.PGline;
import org.postgresql.geometric.PGlseg;
import org.postgresql.geometric.PGpath;
import org.postgresql.geometric.PGpoint;
import org.postgresql.geometric.PGpolygon;
import org.postgresql.util.PGInterval;
import org.postgresql.util.PGmoney;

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
        core.registerCodecOverriding(new PGobjectCodec<>(PGmoney.class, Oids.MONEY, PGmoney::new));
        // Geometric types: the server has no binary getObject shape for these in pg-java's core, so
        // pgjdbc code reads them as their org.postgresql.geometric.* values, parsed from the text form.
        core.registerCodecOverriding(new PGobjectCodec<>(PGpoint.class, Oids.POINT, PGpoint::new));
        core.registerCodecOverriding(new PGobjectCodec<>(PGlseg.class, Oids.LSEG, PGlseg::new));
        core.registerCodecOverriding(new PGobjectCodec<>(PGpath.class, Oids.PATH, PGpath::new));
        core.registerCodecOverriding(new PGobjectCodec<>(PGbox.class, Oids.BOX, PGbox::new));
        core.registerCodecOverriding(new PGobjectCodec<>(PGpolygon.class, Oids.POLYGON, PGpolygon::new));
        core.registerCodecOverriding(new PGobjectCodec<>(PGline.class, Oids.LINE, PGline::new));
        core.registerCodecOverriding(new PGobjectCodec<>(PGcircle.class, Oids.CIRCLE, PGcircle::new));
    }
}
