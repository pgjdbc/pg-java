package org.postgresql.client.compat.internal;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.TypedText;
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
 *   <li>{@link #typeForOid}: generic OID -&gt; {@code typname}/{@code typtype} resolution, used to
 *       surface unknown-typed reads the way pgjdbc shapes them (PGobject for composite/base/range
 *       types, String for enums) and to report real type names in result-set metadata.
 * </ul>
 *
 * <p>Outcomes are cached for the connection's life. A lookup that fails with {@link SQLException}
 * (connection busy with an open streaming result, aborted transaction) is treated as transiently
 * unavailable and retried on the next need.
 *
 * <p>Both resolvers run a catalog query -- a blocking network round trip -- while holding a lock, so
 * the lock is a {@link ReentrantLock} and never {@code synchronized}: a {@code synchronized} monitor
 * held across blocking I/O pins a virtual thread to its carrier, which ADR-0001 forbids throughout
 * the driver. Contention is nil in practice (one instance per connection, and a connection is
 * single-threaded per use, ADR-0005); the lock exists only to keep the caches consistent if an
 * application does share a connection.
 */
public final class HstoreSupport {

    /** Resolution has not been attempted (or only failed transiently). */
    private static final int UNRESOLVED = Integer.MIN_VALUE;

    /** The database has no hstore type. */
    public static final int ABSENT = -1;

    /** Guards {@link #oid} and {@link #types}; never {@code synchronized} (see the class doc). */
    private final ReentrantLock lock = new ReentrantLock();

    private final Connection connection;
    private int oid = UNRESOLVED;

    public HstoreSupport(Connection connection) {
        this.connection = connection;
    }

    /**
     * The database's hstore OID, resolving (and registering the codec) on first need; {@link #ABSENT}
     * when the database has no hstore or it cannot be resolved right now.
     */
    public int resolve() {
        lock.lock();
        try {
            if (oid != UNRESOLVED) {
                return oid;
            }
            PgConnection core = unwrapCore();
            if (core == null) {
                oid = ABSENT; // no core connection will ever appear; do not re-query
                return oid;
            }
            // The hstore extension's own type: a bare typname match could pick a domain named hstore
            // in any schema, another session's temp schema included, and bind Maps with its OID.
            try (Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("SELECT t.oid FROM pg_catalog.pg_type t"
                            + " JOIN pg_catalog.pg_depend d ON d.objid = t.oid AND d.deptype = 'e'"
                            + " AND d.classid OPERATOR(pg_catalog.=) 'pg_catalog.pg_type'::pg_catalog.regclass"
                            + " JOIN pg_catalog.pg_extension e ON e.oid = d.refobjid"
                            + " WHERE e.extname = 'hstore' AND t.typname = 'hstore'")) {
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
        } finally {
            lock.unlock();
        }
    }

    /**
     * The core bind carrier for a {@code Map} parameter -- the hstore literal typed with the resolved
     * OID -- or null when hstore is unavailable (caller falls through to native behavior).
     */
    public Object bindValue(Map<?, ?> map) {
        int resolved = resolve();
        return resolved == ABSENT ? null : new TypedText(resolved, HStoreConverter.toString(map));
    }

    private PgConnection unwrapCore() {
        try {
            return connection.isWrapperFor(PgConnection.class) ? connection.unwrap(PgConnection.class) : null;
        } catch (SQLException e) {
            return null;
        }
    }

    /** A dynamically-resolved type: its {@code pg_type} name and its {@code typtype} class. */
    public record DynamicType(String name, char typtype) {

        /**
         * Whether pgjdbc reads this type's untyped {@code getObject} as a {@code PGobject}: base
         * ('b'), composite ('c'), and range/multirange ('r'/'m') types do; an enum ('e') reads as
         * String (pgjdbc maps it to VARCHAR), and a pseudo-type ('p', e.g. {@code unknown}) keeps
         * the native shape.
         */
        public boolean readsAsPGobject() {
            return typtype == 'b' || typtype == 'c' || typtype == 'r' || typtype == 'm';
        }
    }

    /** Per-connection OID -> {@link DynamicType} cache for {@link #typeForOid}; null values mark misses. */
    private final java.util.Map<Integer, DynamicType> types = new java.util.HashMap<>();

    /** The fixed answer for OID 705; see {@link #typeForOid}. */
    private static final DynamicType UNKNOWN_TYPE = new DynamicType("unknown", 'p');

    /**
     * Resolves a type OID the static tables do not know (a user-defined composite, enum, or
     * extension type -- their OIDs are assigned per database) to its {@code pg_type} name and
     * class, one catalog lookup per distinct OID per connection, cached for the connection's life.
     * Returns null when the OID cannot be resolved (unknown, or the lookup transiently failed -- a
     * failed lookup is not cached, so an aborted transaction does not poison the cache).
     */
    public DynamicType typeForOid(int oid) {
        if (oid == org.postgresql.client.core.Oids.UNKNOWN) {
            // The `unknown` pseudo-type must always read as its native shape, whatever the server's
            // catalog says. PostgreSQL 10 reclassified `unknown` from a base type ('b') to a
            // pseudo-type ('p'), so a catalog lookup answers 'b' on 9.x and 'p' on 10+ -- and 'b'
            // sends it down the PGobject path, so `SELECT 'bare'` read back as a PGobject on 9.4-9.6
            // and as a String everywhere else (found by the 9.1-18 matrix). Normalize to the modern
            // classification here rather than at one call site, and skip a catalog round trip while
            // we are at it: OID 705 is fixed and global.
            return UNKNOWN_TYPE;
        }
        lock.lock();
        try {
            if (types.containsKey(oid)) {
                return types.get(oid);
            }
            try (java.sql.PreparedStatement ps = connection.prepareStatement(
                    "SELECT typname, typtype FROM pg_catalog.pg_type WHERE oid OPERATOR(pg_catalog.=) ?")) {
                ps.setInt(1, oid);
                try (ResultSet rs = ps.executeQuery()) {
                    DynamicType type = rs.next()
                            ? new DynamicType(rs.getString(1), rs.getString(2).charAt(0))
                            : null;
                    types.put(oid, type); // cache the miss too: the OID will not appear later
                    return type;
                }
            } catch (SQLException e) {
                return null; // transient (busy stream, aborted transaction): retry on next need
            }
        } finally {
            lock.unlock();
        }
    }
}
