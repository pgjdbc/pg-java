package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.XAConnection;
import javax.transaction.xa.XAResource;

/**
 * An {@link XAConnection} (C23.16): a {@link javax.sql.PooledConnection} that also exposes an
 * {@link XAResource} bound to the same physical connection, for distributed (two-phase) transactions.
 */
final class PgXAConnection extends PgPooledConnection implements XAConnection {

    private PgXAResource xaResource;

    PgXAConnection(Connection physical) {
        super(physical);
    }

    @Override
    public XAResource getXAResource() throws SQLException {
        if (physical() == null) {
            throw new SQLException("XA connection has been closed");
        }
        if (xaResource == null) {
            xaResource = new PgXAResource(physical());
        }
        return xaResource;
    }
}
