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
 * Per-connection {@code hstore} type resolution (N4.7). hstore is an extension type, so its OID is
 * assigned per database; pgjdbc resolves it lazily from the catalog, and this mirrors that: the
 * first caller that needs it runs one {@code pg_type} lookup on the native connection, and a hit
 * registers an {@link HstoreCodec} on the core connection so reads decode to {@code Map} and
 * result-set metadata reports the type from then on.
 *
 * <p>The outcome (found or absent) is cached for the connection's life. A lookup that fails with
 * {@link SQLException} (connection busy with an open streaming result, aborted transaction) is
 * treated as transiently unavailable and retried on the next need.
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
}
