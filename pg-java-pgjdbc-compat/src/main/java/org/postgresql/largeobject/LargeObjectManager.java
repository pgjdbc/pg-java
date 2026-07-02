package org.postgresql.largeobject;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import org.postgresql.util.PSQLException;

/**
 * pgjdbc-compatible large-object API (N4.3), a shim over the core {@code lo_*} fastpath
 * ({@link CoreConnection#createLargeObject()}, {@link CoreConnection#openLargeObject(long, int)},
 * {@link CoreConnection#unlinkLargeObject(long)}). Obtain one from a connection via
 * {@code conn.unwrap(org.postgresql.PGConnection.class).getLargeObjectAPI()} or by construction.
 *
 * <p>Large objects are only usable inside a transaction, exactly as in pgjdbc.
 */
public class LargeObjectManager {

    /** Open the large object for writing. */
    public static final int WRITE = 0x00020000;

    /** Open the large object for reading. */
    public static final int READ = 0x00040000;

    /** Open the large object for reading and writing. */
    public static final int READWRITE = READ | WRITE;

    private final CoreConnection core;

    /** Builds a manager over the pg-java core connection unwrapped from {@code connection}. */
    public LargeObjectManager(Connection connection) throws SQLException {
        this(connection.unwrap(CoreConnection.class));
    }

    LargeObjectManager(CoreConnection core) {
        this.core = Objects.requireNonNull(core, "core");
    }

    /** Creates a new large object and returns its OID. */
    public long createLO() throws SQLException {
        try {
            return core.createLargeObject();
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /**
     * Creates a new large object and returns its OID. The core creates objects READ|WRITE, so the
     * {@code mode} hint is accepted for pgjdbc source compatibility but does not restrict creation.
     */
    public long createLO(int mode) throws SQLException {
        return createLO();
    }

    /** Opens the large object {@code oid} for reading and writing. */
    public LargeObject open(long oid) throws SQLException {
        return open(oid, READWRITE);
    }

    /** Opens the large object {@code oid} with the given access mode ({@link #READ}/{@link #WRITE}). */
    public LargeObject open(long oid, int mode) throws SQLException {
        try {
            return new LargeObject(core.openLargeObject(oid, mode), oid);
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Deletes (unlinks) the large object {@code oid}. */
    public void unlink(long oid) throws SQLException {
        try {
            core.unlinkLargeObject(oid);
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Alias for {@link #unlink(long)}, matching pgjdbc. */
    public void delete(long oid) throws SQLException {
        unlink(oid);
    }
}
