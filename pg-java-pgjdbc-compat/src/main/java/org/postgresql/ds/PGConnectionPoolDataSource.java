package org.postgresql.ds;

import com.jackdb.pgjava.jdbc.PgConnectionPoolDataSource;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.sql.SQLException;
import javax.sql.ConnectionPoolDataSource;
import javax.sql.PooledConnection;
import org.postgresql.ds.common.BaseDataSource;

/**
 * pgjdbc-compatible {@code org.postgresql.ds.PGConnectionPoolDataSource} (N4.3): the physical
 * connection source a connection pool sits on top of, delegating the pooling contract
 * ({@link PooledConnection}, logical handles, connection events) to the native
 * {@link PgConnectionPoolDataSource}. The driver itself ships no pool, same as pgjdbc.
 */
public class PGConnectionPoolDataSource extends BaseDataSource implements ConnectionPoolDataSource, Serializable {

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
        return configureNative().getPooledConnection(user, password);
    }

    /** Whether logical connections start in auto-commit mode (accepted for pgjdbc compatibility). */
    public void setDefaultAutoCommit(boolean defaultAutoCommit) {
        this.defaultAutoCommit = defaultAutoCommit;
    }

    public boolean isDefaultAutoCommit() {
        return defaultAutoCommit;
    }

    /** Builds a native pool source from the current JavaBean state. */
    private PgConnectionPoolDataSource configureNative() {
        PgConnectionPoolDataSource ds = new PgConnectionPoolDataSource();
        ds.setServerName(getServerName());
        if (getPortNumber() != 0) {
            ds.setPortNumber(getPortNumber());
        }
        ds.setDatabaseName(getDatabaseName());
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
