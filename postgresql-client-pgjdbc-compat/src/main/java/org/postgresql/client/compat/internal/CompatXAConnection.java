package org.postgresql.client.compat.internal;

import java.sql.SQLException;
import java.util.Properties;
import javax.sql.XAConnection;
import javax.transaction.xa.XAResource;

/** The compat view of a native {@link XAConnection}; see {@link CompatPooledConnection}. */
public final class CompatXAConnection extends CompatPooledConnection implements XAConnection {

    public CompatXAConnection(XAConnection delegate, Properties pgjdbcProperties) {
        // Auto-commit on an XA connection is the transaction manager's business, not a default's.
        super(delegate, pgjdbcProperties, null);
    }

    @Override
    public XAResource getXAResource() throws SQLException {
        return ((XAConnection) delegate()).getXAResource();
    }
}
