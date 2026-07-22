package org.postgresql.internal;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.TypedText;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import org.postgresql.util.HStoreConverter;

/**
 * Per-connection dynamic-type resolution (N4.7): types whose OIDs are assigned per database --
 * extension types, user-defined composites, enums, domains -- resolved lazily from the catalog,
 * mirroring pgjdbc's TypeInfoCache. Two facilities:
 *
 * <ul>
 *   <li>{@code hstore}: the first caller that needs it runs one {@code pg_type} lookup by name,
 *       and a hit registers an {@link HstoreCodec} on the core connection so reads decode to
 *       {@code Map} and result-set metadata reports the type from then on.
 *   <li>{@link #typeNameForOid}: generic OID -&gt; {@code typname} resolution, used to surface
 *       unknown-typed reads as {@link org.postgresql.util.PGobject} carrying the real type name.
 * </ul>
 *
 * <p>Outcomes are cached for the connection's life. A lookup that fails with {@link SQLException}
 * (connection busy with an open streaming result, aborted transaction) is treated as transiently
 * unavailable and retried on the next need.
 */
public final class HstoreSupport {

    /** Resolution has not been attempted (or only failed transiently). */
    private static final int UNRESOLVED = Integer.MIN_VALUE;

    /** The database has no hstore type. */
    public static final int ABSENT = -1;

    private final Connection connection;
    private int oid = UNRESOLVED;

    public HstoreSupport(Connection connection) {
        this.connection = connection;
    }

    /**
     * The database's hstore OID, resolving (and registering the codec) on first need; {@link #ABSENT}
     * when the database has no hstore or it cannot be resolved right now.
     */
    public synchronized int resolve() {
        if (oid != UNRESOLVED) {
            return oid;
        }
        CoreConnection core = unwrapCore();
        if (core == null) {
            oid = ABSENT; // no core connection will ever appear; do not re-query
            return oid;
        }
        try (Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT oid FROM pg_type WHERE typname = 'hstore' LIMIT 1")) {
            if (rs.next()) {
                int resolved = rs.getInt(1);
                core.registerCodecOverriding(new HstoreCodec(resolved));
                oid = resolved;
            } else {
                oid = ABSENT;
            }
        } catch (SQLException e) {
            return ABSENT; // transient (busy stream, aborted transaction): leave unresolved, retry later
        }
        return oid;
    }

    /**
     * The core bind carrier for a {@code Map} parameter -- the hstore literal typed with the resolved
     * OID -- or null when hstore is unavailable (caller falls through to native behavior).
     */
    public Object bindValue(Map<?, ?> map) {
        int resolved = resolve();
        return resolved == ABSENT ? null : new TypedText(resolved, HStoreConverter.toString(map));
    }

    private CoreConnection unwrapCore() {
        try {
            return connection.isWrapperFor(CoreConnection.class) ? connection.unwrap(CoreConnection.class) : null;
        } catch (SQLException e) {
            return null;
        }
    }

    /** Per-connection OID -> pg_type.typname cache for {@link #typeNameForOid}; null values mark misses. */
    private final java.util.Map<Integer, String> typeNames = new java.util.HashMap<>();

    /**
     * Resolves a type OID the static tables do not know (a user-defined composite, enum, domain,
     * or extension type -- their OIDs are assigned per database) to its {@code pg_type} name, one
     * catalog lookup per distinct OID per connection, cached for the connection's life. Returns
     * null when the OID cannot be resolved (unknown, or the lookup transiently failed -- a failed
     * lookup is not cached, so an aborted transaction does not poison the cache).
     */
    public synchronized String typeNameForOid(int oid) {
        if (typeNames.containsKey(oid)) {
            return typeNames.get(oid);
        }
        try (java.sql.PreparedStatement ps = connection.prepareStatement("SELECT typname FROM pg_type WHERE oid = ?")) {
            ps.setInt(1, oid);
            try (ResultSet rs = ps.executeQuery()) {
                String name = rs.next() ? rs.getString(1) : null;
                typeNames.put(oid, name); // cache the miss too: the OID will not appear later
                return name;
            }
        } catch (SQLException e) {
            return null; // transient (busy stream, aborted transaction): retry on next need
        }
    }
}
