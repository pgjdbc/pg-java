package org.postgresql.ds;

import com.jackdb.pgjava.jdbc.PgSimpleDataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * pgjdbc-compatible {@code org.postgresql.ds.PGSimpleDataSource} (N4.3): a non-pooling
 * {@link DataSource} that hands out plain connections, delegating to the native
 * {@link PgSimpleDataSource}. It exposes the pgjdbc JavaBean properties (server/port/database/user/
 * password/application name and a full URL) so code and frameworks that configure the pgjdbc data
 * source by name work unchanged.
 */
public class PGSimpleDataSource implements DataSource {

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

    public String getApplicationName() {
        return delegate.getApplicationName();
    }

    /** Sets an arbitrary pg-java connection property by name. */
    public void setProperty(String name, String value) {
        delegate.setProperty(name, value);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return delegate.getConnection();
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return delegate.getConnection(username, password);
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

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }
}
