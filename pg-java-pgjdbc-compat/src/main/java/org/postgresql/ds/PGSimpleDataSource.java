package org.postgresql.ds;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.postgresql.ds.common.BaseDataSource;

/**
 * pgjdbc-compatible {@code org.postgresql.ds.PGSimpleDataSource} (N4.3): a non-pooling
 * {@link DataSource} over the common {@link BaseDataSource} JavaBean configuration. Connections are
 * opened through the compat driver, so they carry the pgjdbc vendor-extension ring.
 */
public class PGSimpleDataSource extends BaseDataSource implements DataSource, Serializable {

    @Override
    public String getDescription() {
        return "Non-Pooling DataSource from pg-java pgjdbc-compat";
    }

    @Override
    public Connection getConnection() throws SQLException {
        return super.getConnection();
    }

    @Override
    public Connection getConnection(String user, String password) throws SQLException {
        return super.getConnection(user, password);
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("Cannot unwrap to " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        writeBaseObject(out);
    }

    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        readBaseObject(in);
    }
}
