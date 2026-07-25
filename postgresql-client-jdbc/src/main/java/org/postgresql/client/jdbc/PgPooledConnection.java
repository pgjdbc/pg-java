package org.postgresql.client.jdbc;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.ConnectionEvent;
import javax.sql.ConnectionEventListener;
import javax.sql.PooledConnection;
import javax.sql.StatementEventListener;

/**
 * A {@link PooledConnection} (C23.16) wrapping one physical {@link Connection} for an external pool.
 *
 * <p>{@link #getConnection()} returns a lightweight logical handle (a dynamic proxy): closing it
 * does not close the physical connection but fires {@code connectionClosed} so the pool can reclaim
 * it; a fatal {@link SQLException} (SQLSTATE class 08) fires {@code connectionErrorOccurred}. The
 * driver ships no pool of its own (ADR design); this is the SPI an external pooler builds on.
 */
class PgPooledConnection implements PooledConnection {

    private final List<ConnectionEventListener> listeners = new CopyOnWriteArrayList<>();
    private Connection physical;
    private LogicalHandle current;

    PgPooledConnection(Connection physical) {
        this.physical = physical;
    }

    /** The underlying physical connection (for the XA resource), or null once closed. */
    protected final Connection physical() {
        return physical;
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (physical == null) {
            throw new SQLException("pooled connection has been closed");
        }
        if (current != null) {
            current.closed = true; // a new handle silently supersedes any prior one
        }
        current = new LogicalHandle();
        return (Connection) Proxy.newProxyInstance(
                PgPooledConnection.class.getClassLoader(), new Class<?>[] {Connection.class}, current);
    }

    @Override
    public void close() throws SQLException {
        if (physical != null) {
            try {
                physical.close();
            } finally {
                physical = null;
                current = null;
            }
        }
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
        // statement pooling is not implemented; statement events are never fired
    }

    @Override
    public void removeStatementEventListener(StatementEventListener listener) {
        // see addStatementEventListener
    }

    private void fireClosed() {
        ConnectionEvent event = new ConnectionEvent(this);
        for (ConnectionEventListener listener : listeners) {
            listener.connectionClosed(event);
        }
    }

    private void fireError(SQLException error) {
        ConnectionEvent event = new ConnectionEvent(this, error);
        for (ConnectionEventListener listener : listeners) {
            listener.connectionErrorOccurred(event);
        }
    }

    /** The proxy handler for a logical connection handle over the physical connection. */
    private final class LogicalHandle implements InvocationHandler {
        private boolean closed;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "close" -> {
                    if (!closed) {
                        closed = true;
                        fireClosed();
                    }
                    return null;
                }
                case "isClosed" -> {
                    return closed || physical == null;
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                default -> {
                    // fall through to delegation
                }
            }
            if (closed || physical == null) {
                throw new SQLException("connection handle is closed");
            }
            try {
                return method.invoke(physical, args);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                if (cause instanceof SQLException sqlException) {
                    if (isFatal(sqlException)) {
                        fireError(sqlException);
                    }
                    throw sqlException;
                }
                throw cause;
            }
        }

        private boolean isFatal(SQLException error) {
            String state = error.getSQLState();
            return state != null && state.startsWith("08");
        }
    }
}
