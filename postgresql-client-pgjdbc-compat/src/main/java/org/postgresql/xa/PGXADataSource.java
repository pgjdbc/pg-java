package org.postgresql.xa;

import java.sql.SQLException;
import javax.sql.XAConnection;
import javax.sql.XADataSource;
import org.postgresql.client.jdbc.PgXADataSource;
import org.postgresql.ds.common.BaseDataSource;

/**
 * pgjdbc-compatible {@code org.postgresql.xa.PGXADataSource} (N4.3): distributed-transaction
 * connections over the common {@link BaseDataSource} JavaBean configuration, delegating the XA
 * contract (real two-phase commit via {@code PREPARE TRANSACTION} / {@code COMMIT PREPARED}) to
 * the native {@link PgXADataSource}.
 */
public class PGXADataSource extends BaseDataSource implements XADataSource {

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public PGXADataSource() {}

    @Override
    public String getDescription() {
        return "XADataSource from pg-java pgjdbc-compat";
    }

    @Override
    public XAConnection getXAConnection() throws SQLException {
        return getXAConnection(getUser(), getPassword());
    }

    @Override
    public XAConnection getXAConnection(String user, String password) throws SQLException {
        return configureNative().getXAConnection(user, password);
    }

    /** Builds a native XA source from the current JavaBean state. */
    private PgXADataSource configureNative() {
        PgXADataSource ds = new PgXADataSource();
        copyIdentityTo(ds::setServerName, ds::setPortNumber, ds::setDatabaseName);
        return ds;
    }
}
