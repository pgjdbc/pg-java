package org.postgresql.core;

import java.sql.SQLException;
import org.postgresql.jdbc.AutoSave;

/**
 * The compat surface for pgjdbc's internal {@code org.postgresql.core.QueryExecutor}. In pgjdbc this
 * is the protocol engine itself -- it owns the socket, encodes messages, and drives every query. It
 * is reached with {@code connection.unwrap(BaseConnection.class).getQueryExecutor()}.
 *
 * <p>pg-java has no equivalent object to hand out, and would not hand out its own if it did: the
 * execution path is not a supported extension point (ADR-0020). What ported code actually reads
 * through this handle is a small set of connection-level facts, and those are what this interface
 * declares -- served from the same core connection that answers {@link BaseConnection}. It is a view
 * onto the connection, not the engine.
 *
 * <p>The mutators follow the compat layer's usual split: setting a knob to the value the driver
 * already behaves as is a no-op, and asking for anything else throws
 * {@link UnsupportedOperationException} rather than silently doing nothing. Ported code that only
 * reasserts the default keeps working; code that depends on flipping the behavior finds out.
 */
public interface QueryExecutor {

    /** The connection's autosave mode. */
    AutoSave getAutoSave();

    /**
     * Sets the autosave mode.
     *
     * @throws UnsupportedOperationException for any mode other than the current one; the mode is
     *     fixed at connect time by the {@code autosave} connection property
     */
    void setAutoSave(AutoSave autoSave);

    /** The connection's current transaction status. */
    TransactionState getTransactionState() throws SQLException;

    /**
     * Whether a DDL statement invalidates the prepared-statement cache.
     *
     * @throws UnsupportedOperationException when set to false; pg-java always invalidates, because a
     *     stale server-side plan is a wrong answer rather than a slow one (ADR-0012)
     */
    void setFlushCacheOnDdl(boolean flushCacheOnDdl);

    /**
     * Whether {@code DEALLOCATE ALL} invalidates the prepared-statement cache.
     *
     * @throws UnsupportedOperationException when set to false, for the same reason as
     *     {@link #setFlushCacheOnDdl(boolean)}
     */
    void setFlushCacheOnDeallocate(boolean flushCacheOnDeallocate);

    /**
     * Stops sending values of this type in the binary format.
     *
     * @throws UnsupportedOperationException always; pg-java picks the format per registered codec
     *     rather than from a per-OID allow-list, so the way to change it is to register a codec
     *     ({@code PgConnection.registerCodecOverriding})
     */
    void removeBinarySendOid(int oid);

    /**
     * Stops reading values of this type in the binary format.
     *
     * @throws UnsupportedOperationException always, for the same reason as
     *     {@link #removeBinarySendOid(int)}
     */
    void removeBinaryReceiveOid(int oid);

    /** The server's version in numeric XXYYZZ form. */
    int getServerVersionNum() throws SQLException;

    /** The negotiated protocol version's minor number ({@code 0} for 3.0, {@code 2} for 3.2). */
    int getProtocolVersion() throws SQLException;
}
