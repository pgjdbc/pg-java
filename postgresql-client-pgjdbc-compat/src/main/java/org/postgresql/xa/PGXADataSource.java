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

    /**
     * Builds a native XA source from the current JavaBean state: the identity, everything in the
     * property bag, and the defaults the compat {@link org.postgresql.Driver} applies to an
     * ordinary connection.
     *
     * <p>The bag matters. This used to copy the server, port and database and nothing else, so an
     * XA source configured with {@code sslmode=verify-full} connected on the default policy
     * instead -- the configuration was accepted and silently ignored. It also has to carry the
     * compat driver's own defaults, because this path builds the native data source directly
     * rather than going through {@code Driver.connect}, and a drop-in that behaves one way for
     * {@code getConnection} and another for {@code getXAConnection} is not a drop-in.
     */
    private PgXADataSource configureNative() throws SQLException {
        PgXADataSource ds = new PgXADataSource();
        copyIdentityTo(ds::setServerName, ds::setPortNumber, ds::setDatabaseName);
        // pgjdbc reads no environment and sends a password whenever the server asks; the compat
        // driver matches both, and so must this path. Set first, so an explicit bag entry wins.
        ds.setProperty("ignoreEnvironment", "true");
        ds.setProperty("allowUnencryptedPasswordAuth", "true");
        copyPropertiesTo(ds::setProperty);
        ds.setLoginTimeout(getLoginTimeout());
        return ds;
    }
}
