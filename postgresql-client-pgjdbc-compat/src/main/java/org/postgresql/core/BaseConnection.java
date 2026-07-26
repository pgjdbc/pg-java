package org.postgresql.core;

import java.sql.Connection;
import java.sql.SQLException;
import org.postgresql.PGConnection;

/**
 * The compat surface for pgjdbc's internal {@code org.postgresql.core.BaseConnection}. In pgjdbc this is
 * the internal connection contract that unions the JDBC {@link Connection} surface with the vendor ring;
 * ported code reaches it with {@code connection.unwrap(BaseConnection.class)}. The pg-java compat driver
 * exposes it as an interface over {@link Connection} and {@link PGConnection} plus the members ported
 * code needs -- currently {@link #getTransactionState()}, {@link #isColumnSanitiserDisabled()}, {@link #getTypeInfo()} and
 * the {@code haveMinimumServerVersion} pair.
 * The query executor is deliberately not surfaced.
 */
public interface BaseConnection extends Connection, PGConnection {

    /** The connection's current transaction status. */
    TransactionState getTransactionState();

    /**
     * Whether column-label lookup is case-sensitive. Always {@code false}: pg-java's
     * {@code findColumn} tries the label exactly, then case-insensitively, which is pgjdbc's
     * behavior with the sanitiser <em>enabled</em>. There is no way to turn that off --
     * {@code disableColumnSanitiser} is classified UNSUPPORTED and ignored -- so this reports what
     * the driver actually does rather than echoing the property back.
     */
    boolean isColumnSanitiserDisabled();

    /** The connection's view of the type catalog (OIDs, type names, JDBC type codes). */
    TypeInfo getTypeInfo();

    /** Whether the connected server is at least {@code version}, in numeric XXYYZZ form. */
    boolean haveMinimumServerVersion(int version) throws SQLException;

    /** Whether the connected server is at least {@code version}. */
    boolean haveMinimumServerVersion(Version version) throws SQLException;
}
