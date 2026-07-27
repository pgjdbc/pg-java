package org.postgresql.client.compat.internal;

import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.client.core.Oids;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.UserTypeCodecs;
import org.postgresql.geometric.PGbox;
import org.postgresql.geometric.PGcircle;
import org.postgresql.geometric.PGline;
import org.postgresql.geometric.PGlseg;
import org.postgresql.geometric.PGpath;
import org.postgresql.geometric.PGpoint;
import org.postgresql.geometric.PGpolygon;
import org.postgresql.util.PGInterval;
import org.postgresql.util.PGmoney;
import org.postgresql.util.PGobject;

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
        PgConnection core;
        try {
            if (!connection.isWrapperFor(PgConnection.class)) {
                return;
            }
            core = connection.unwrap(PgConnection.class);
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

        // Arrays of those same types. Registering the scalar codec is not enough: binding a List
        // resolves an array codec by the element's Java class, and without one the bind fails
        // outright rather than degrading. The box array is deliberately absent -- box[] uses ';' as
        // its element delimiter and the array codec assumes ',' (docs/follow-up.md).
        registerArray(core, PGInterval.class, Oids.INTERVAL, Oids.INTERVAL_ARRAY);
        registerArray(core, PGmoney.class, Oids.MONEY, Oids.MONEY_ARRAY);
        registerArray(core, PGpoint.class, Oids.POINT, Oids.POINT_ARRAY);
        registerArray(core, PGlseg.class, Oids.LSEG, Oids.LSEG_ARRAY);
        registerArray(core, PGpath.class, Oids.PATH, Oids.PATH_ARRAY);
        registerArray(core, PGpolygon.class, Oids.POLYGON, Oids.POLYGON_ARRAY);
        registerArray(core, PGline.class, Oids.LINE, Oids.LINE_ARRAY);
        registerArray(core, PGcircle.class, Oids.CIRCLE, Oids.CIRCLE_ARRAY);

        // A plain PGobject names its own type ("Evil.Table", a domain, an extension type), so its
        // array has no OID we could know here. Binding it under the unspecified OID sends the array
        // literal and lets the server's own cast decide, which is what ported code writes anyway
        // (`?::"Evil.Table"[]`). Only the exact PGobject class maps here; the subclasses above keep
        // their own typed registrations.
        core.registerCodecOverriding(untypedObjectArray());
        core.codecs().registerArrayForElement(PGobject.class, untypedObjectArray());
    }

    /** Registers the array codec for a PGobject subclass whose element and array OIDs are known. */
    private static void registerArray(PgConnection core, Class<? extends PGobject> type, int elementOid, int arrayOid) {
        Codec<?> element = core.codecs().forOid(elementOid);
        if (element == null) {
            return; // the scalar registration above did not take; nothing to build an array on
        }
        Codec<?> array = UserTypeCodecs.arrayCodec(arrayOid, element);
        core.registerCodecOverriding(array);
        core.codecs().registerArrayForElement(type, array);
    }

    /** An array codec over plain PGobject values, carrying no type OID of its own. */
    private static Codec<?> untypedObjectArray() {
        PGobjectCodec<PGobject> element = new PGobjectCodec<>(PGobject.class, Oids.UNSPECIFIED, text -> {
            PGobject value = new PGobject();
            value.setValue(text);
            return value;
        });
        return UserTypeCodecs.arrayCodec(Oids.UNSPECIFIED, element);
    }
}
