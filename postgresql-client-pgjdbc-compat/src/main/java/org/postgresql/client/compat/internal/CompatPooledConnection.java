package org.postgresql.client.compat.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.ConnectionEvent;
import javax.sql.ConnectionEventListener;
import javax.sql.PooledConnection;
import javax.sql.StatementEventListener;
import org.jspecify.annotations.Nullable;

/**
 * The compat view of a native {@link PooledConnection}. Each logical handle gets what
 * {@code Driver.connect} gives a plain connection -- the emulated {@code readOnly} and the pgjdbc
 * vendor-extension ring -- plus pgjdbc's {@code defaultAutoCommit} when the pooling source sets one.
 * Connection events are re-fired with this object as their source, since a pool matches events to
 * the pooled connection it handed out.
 */
public class CompatPooledConnection implements PooledConnection {

    private final PooledConnection delegate;
    private final Properties pgjdbcProperties;
    private final @Nullable Boolean defaultAutoCommit;
    private final List<ConnectionEventListener> listeners = new CopyOnWriteArrayList<>();

    public CompatPooledConnection(
            PooledConnection delegate, Properties pgjdbcProperties, @Nullable Boolean defaultAutoCommit) {
        this.delegate = delegate;
        this.pgjdbcProperties = pgjdbcProperties;
        this.defaultAutoCommit = defaultAutoCommit;
        delegate.addConnectionEventListener(new ConnectionEventListener() {
            @Override
            public void connectionClosed(ConnectionEvent event) {
                ConnectionEvent ours = new ConnectionEvent(CompatPooledConnection.this);
                listeners.forEach(listener -> listener.connectionClosed(ours));
            }

            @Override
            public void connectionErrorOccurred(ConnectionEvent event) {
                ConnectionEvent ours = new ConnectionEvent(CompatPooledConnection.this, event.getSQLException());
                listeners.forEach(listener -> listener.connectionErrorOccurred(ours));
            }
        });
    }

    /** The native pooled connection, for a subclass that exposes more of it. */
    protected final PooledConnection delegate() {
        return delegate;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection handle = delegate.getConnection();
        if (defaultAutoCommit != null) {
            handle.setAutoCommit(defaultAutoCommit);
        }
        return CompatDriverHooks.finishConnection(handle, pgjdbcProperties);
    }

    @Override
    public void close() throws SQLException {
        delegate.close();
    }

    @Override
    public void addConnectionEventListener(ConnectionEventListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeConnectionEventListener(ConnectionEventListener listener) {
        listeners.remove(listener);
    }

    @Override
    public void addStatementEventListener(StatementEventListener listener) {
        delegate.addStatementEventListener(listener);
    }

    @Override
    public void removeStatementEventListener(StatementEventListener listener) {
        delegate.removeStatementEventListener(listener);
    }
}
