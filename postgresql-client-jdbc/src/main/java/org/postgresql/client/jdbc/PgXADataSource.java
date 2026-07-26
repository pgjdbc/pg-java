package org.postgresql.client.jdbc;

import java.io.PrintWriter;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;
import javax.sql.XAConnection;
import javax.sql.XADataSource;

/**
 * An {@link XADataSource} (C23.16): the factory a transaction manager uses to obtain
 * {@link XAConnection}s for distributed transactions. Configuration mirrors {@link PgSimpleDataSource}
 * (delegated to an internal instance); each {@code getXAConnection} opens a fresh physical connection
 * wrapped in a {@link PgXAConnection} whose {@code XAResource} drives PostgreSQL prepared transactions.
 */
public final class PgXADataSource implements XADataSource {

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public PgXADataSource() {}

    private final PgSimpleDataSource delegate = new PgSimpleDataSource();

    public void setUrl(String url) {
        delegate.setUrl(url);
    }

    public String getUrl() {
        return delegate.getUrl();
    }

    public void setServerName(String serverName) {
        delegate.setServerName(serverName);
    }

    public String getServerName() {
        return delegate.getServerName();
    }

    public void setPortNumber(int portNumber) {
        delegate.setPortNumber(portNumber);
    }

    public int getPortNumber() {
        return delegate.getPortNumber();
    }

    public void setDatabaseName(String databaseName) {
        delegate.setDatabaseName(databaseName);
    }

    public String getDatabaseName() {
        return delegate.getDatabaseName();
    }

    public void setUser(String user) {
        delegate.setUser(user);
    }

    public String getUser() {
        return delegate.getUser();
    }

    public void setPassword(String password) {
        delegate.setPassword(password);
    }

    public void setApplicationName(String applicationName) {
        delegate.setApplicationName(applicationName);
    }

    public void setProperty(String name, String value) {
        delegate.setProperty(name, value);
    }

    @Override
    public XAConnection getXAConnection() throws SQLException {
        return new PgXAConnection(delegate.getConnection());
    }

    @Override
    public XAConnection getXAConnection(String user, String password) throws SQLException {
        return new PgXAConnection(delegate.getConnection(user, password));
    }

    @Override
    public PrintWriter getLogWriter() {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }
}
