package org.postgresql.client.compat.internal;

import java.util.Map;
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
 * The canonical mapping from a PostgreSQL type name to the {@code org.postgresql.*} {@link PGobject}
 * subclass the compat layer materializes for it (the same set {@link CompatTypes} registers codecs for).
 * Used when a NULL value is read as a typed {@code getObject(col, PGobject-subclass)}: pgjdbc returns a
 * non-null instance of the column type's subclass with a null value, so the compat layer needs to know
 * which subclass a type name maps to independently of any decoded value.
 */
public final class PGobjectRegistry {

    private static final Map<String, Class<? extends PGobject>> BY_NAME = Map.of(
            "interval", PGInterval.class,
            "money", PGmoney.class,
            "point", PGpoint.class,
            "lseg", PGlseg.class,
            "path", PGpath.class,
            "box", PGbox.class,
            "polygon", PGpolygon.class,
            "line", PGline.class,
            "circle", PGcircle.class);

    private PGobjectRegistry() {}

    /**
     * The {@link PGobject} subclass mapped to {@code typeName}, or {@code null} when the type has no
     * dedicated subclass and a bare {@link PGobject} should be used.
     */
    public static Class<? extends PGobject> subtypeFor(String typeName) {
        return typeName == null ? null : BY_NAME.get(typeName);
    }
}
