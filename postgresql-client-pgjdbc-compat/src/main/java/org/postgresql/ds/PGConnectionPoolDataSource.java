package org.postgresql.ds;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.sql.SQLException;
import javax.sql.ConnectionPoolDataSource;
import javax.sql.PooledConnection;
import org.postgresql.client.compat.internal.CompatPooledConnection;
import org.postgresql.client.jdbc.PgConnectionPoolDataSource;
import org.postgresql.ds.common.BaseDataSource;

/**
 * pgjdbc-compatible {@code org.postgresql.ds.PGConnectionPoolDataSource} (N4.3): the physical
 * connection source a connection pool sits on top of, delegating the pooling contract
 * ({@link PooledConnection}, logical handles, connection events) to the native
 * {@link PgConnectionPoolDataSource}. The driver itself ships no pool, same as pgjdbc.
 */
public class PGConnectionPoolDataSource extends BaseDataSource implements ConnectionPoolDataSource, Serializable {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public PGConnectionPoolDataSource() {}

    private boolean defaultAutoCommit = true;

    @Override
    public String getDescription() {
        return "ConnectionPoolDataSource from pg-java pgjdbc-compat";
    }

    @Override
    public PooledConnection getPooledConnection() throws SQLException {
        return getPooledConnection(getUser(), getPassword());
    }

    @Override
    public PooledConnection getPooledConnection(String user, String password) throws SQLException {
        return new CompatPooledConnection(
                configureNative().getPooledConnection(user, password), pgjdbcProperties(), defaultAutoCommit);
    }

    /** Whether each logical connection starts in auto-commit mode, as in pgjdbc. */
    public void setDefaultAutoCommit(boolean defaultAutoCommit) {
        this.defaultAutoCommit = defaultAutoCommit;
    }

    public boolean isDefaultAutoCommit() {
        return defaultAutoCommit;
    }

    /**
     * Builds a native pool source from the current JavaBean state, the same way
     * {@link org.postgresql.xa.PGXADataSource} does. This used to copy only the server, port and
     * database, so a pool configured with {@code sslmode=verify-full} fell back to plaintext
     * against a server that declined TLS.
     */
    private PgConnectionPoolDataSource configureNative() throws SQLException {
        PgConnectionPoolDataSource ds = new PgConnectionPoolDataSource();
        ds.setUrl(nativeIdentityUrl());
        copyNativePropertiesTo(ds::setProperty);
        ds.setLoginTimeout(getLoginTimeout());
        return ds;
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        writeBaseObject(out);
        out.writeBoolean(defaultAutoCommit);
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        readBaseObject(in);
        defaultAutoCommit = in.readBoolean();
    }
}
