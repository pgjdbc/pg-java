package org.postgresql.core;

import java.sql.Connection;
import org.postgresql.PGConnection;

/**
 * The compat surface for pgjdbc's internal {@code org.postgresql.core.BaseConnection}. In pgjdbc this is
 * the internal connection contract that unions the JDBC {@link Connection} surface with the vendor ring;
 * ported code reaches it with {@code connection.unwrap(BaseConnection.class)}. The pg-java compat driver
 * exposes it as an interface over {@link Connection} and {@link PGConnection} plus the members ported
 * code needs -- currently {@link #getTransactionState()}. Deeper internals (the query executor, the type
 * cache) are deliberately not surfaced.
 */
public interface BaseConnection extends Connection, PGConnection {

    /** The connection's current transaction status. */
    TransactionState getTransactionState();
}
