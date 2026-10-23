package org.postgresql.client.jdbc;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;
import javax.sql.DataSource;
import org.postgresql.client.core.internal.jdbc.ConnectionStringRedaction;

/**
 * A minimal {@link DataSource} that hands out plain connections with no pooling (C23.5).
 *
 * <p>JDBC users expect a {@code DataSource} early. This one is a thin factory over {@link PgDriver}:
 * configure it with a full JDBC {@code url}, or with the individual server/port/database/user
 * fields, and each {@code getConnection} opens a fresh {@link PgConnection}. Pooling and the
 * {@code ConnectionPoolDataSource}/{@code XADataSource} variants are deliberately out of scope here.
 */
public final class PgSimpleDataSource implements DataSource {

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public PgSimpleDataSource() {}

    private final PgDriver driver = new PgDriver();
    private final Properties properties = new Properties();

    private String url;
    private String serverName = "localhost";
    private int portNumber = 5432;
    private String databaseName;
    private String user;
    private String password;
    private String applicationName;
    private int loginTimeoutSeconds;
    private PrintWriter logWriter;

    // -- Configuration (JavaBeans-style setters). --

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUrl() {
        return url;
    }

    /**
     * Sets the host. The value is spliced into a connection URL, so a character that would end the
     * host part there is refused: {@code db?sslmode=disable&x=} would otherwise turn off the TLS
     * policy configured on this data source, or name another host and user.
     */
    public void setServerName(String serverName) {
        if (serverName != null) {
            for (int i = 0; i < serverName.length(); i++) {
                char c = serverName.charAt(i);
                if (c <= ' ' || "/?#@&,=%\\".indexOf(c) >= 0) {
                    throw new IllegalArgumentException("invalid character in serverName: '" + c + "'");
                }
            }
        }
        this.serverName = serverName;
    }

    public String getServerName() {
        return serverName;
    }

    public void setPortNumber(int portNumber) {
        this.portNumber = portNumber;
    }

    public int getPortNumber() {
        return portNumber;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setUser(String user) {
        this.user = user;
    }

    public String getUser() {
        return user;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public void setApplicationName(String applicationName) {
        this.applicationName = applicationName;
    }

    public String getApplicationName() {
        return applicationName;
    }

    /** Sets an arbitrary connection property forwarded to the driver. */
    public void setProperty(String name, String value) {
        if (value == null) {
            properties.remove(name);
        } else {
            properties.setProperty(name, value);
        }
    }

    // -- Connection factory. --

    @Override
    public Connection getConnection() throws SQLException {
        return getConnection(user, password);
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        Properties info = new Properties();
        info.putAll(properties);
        if (username != null) {
            info.setProperty("user", username);
        }
        if (password != null) {
            info.setProperty("password", password);
        }
        if (applicationName != null) {
            info.setProperty("application_name", applicationName);
        }
        if (loginTimeoutSeconds > 0) {
            // JDBC loginTimeout bounds the whole connection attempt, so map it to core's
            // loginTimeout (the full handshake including auth). Also bound the TCP connect
            // phase with the same budget unless the caller configured connect_timeout
            // explicitly, since core's loginTimeout only starts once the socket is connected.
            String seconds = Integer.toString(loginTimeoutSeconds);
            info.setProperty("loginTimeout", seconds);
            if (!info.containsKey("connect_timeout")) {
                info.setProperty("connect_timeout", seconds);
            }
        }
        // This DataSource holds its own native driver and is explicitly the native one, so it must claim
        // the jdbc:postgresql: scheme even when a compat/pgjdbc org.postgresql.Driver is co-registered --
        // otherwise the driver's AUTO yield policy (ADR-0015) would return null and the DataSource would be
        // unusable. An explicit claimPostgresqlScheme (URL query or property) still wins.
        if (!info.containsKey("claimPostgresqlScheme")) {
            info.setProperty("claimPostgresqlScheme", "always");
        }
        Connection connection = driver.connect(effectiveUrl(), info);
        if (connection == null) {
            // A URL that missed the scheme check can still carry a password (ADR-0010).
            throw new SQLException("invalid data source URL: " + ConnectionStringRedaction.redactUrl(effectiveUrl()));
        }
        return connection;
    }

    String effectiveUrl() {
        if (url != null) {
            return url;
        }
        return "jdbc:postgresql://" + serverName + ':' + portNumber + '/'
                + (databaseName == null ? "" : PgDriver.encode(databaseName));
    }

    // -- CommonDataSource. --

    @Override
    public PrintWriter getLogWriter() {
        return logWriter;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        this.logWriter = out;
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        if (seconds < 0) {
            throw new SQLException("login timeout must be >= 0");
        }
        this.loginTimeoutSeconds = seconds;
    }

    @Override
    public int getLoginTimeout() {
        return loginTimeoutSeconds;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("java.util.logging is not used; logging is via SLF4J");
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
