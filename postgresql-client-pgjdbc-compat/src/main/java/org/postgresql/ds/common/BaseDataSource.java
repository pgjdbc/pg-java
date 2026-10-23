package org.postgresql.ds.common;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.PrintWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;
import javax.naming.NamingException;
import javax.naming.RefAddr;
import javax.naming.Reference;
import javax.naming.Referenceable;
import javax.naming.StringRefAddr;
import javax.sql.CommonDataSource;
import org.postgresql.PGProperty;
import org.postgresql.client.compat.internal.CompatDriverHooks;
import org.postgresql.client.core.PgConfigurationException;
import org.postgresql.client.core.internal.jdbc.ConnectionStringRedaction;
import org.postgresql.client.core.internal.jdbc.PercentDecoding;

/**
 * pgjdbc-compatible {@code org.postgresql.ds.common.BaseDataSource} (N4.3): the common JavaBean
 * base of the compat DataSource family. It holds the pgjdbc-style connection configuration
 * (servers, ports, database, credentials, and a property bag keyed by pgjdbc property names) and
 * renders it as a {@code jdbc:postgresql:} URL; {@link #getConnection()} connects through the
 * compat {@link org.postgresql.Driver}, so the pgjdbc property spellings are translated and the
 * returned connections carry the vendor-extension ring ({@code unwrap(PGConnection.class)} works).
 */
public abstract class BaseDataSource implements CommonDataSource, Referenceable {

    /** Public no-arg constructor, required by the JavaBean/DataSource contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public BaseDataSource() {}

    private String[] serverNames = new String[] {"localhost"};
    private int[] portNumbers = new int[] {0};
    private String databaseName = "";
    private String user;
    private String password;
    private Properties properties = new Properties();
    private int loginTimeout;
    private transient PrintWriter logWriter;

    /** A short human-readable description of this DataSource flavor. */
    public abstract String getDescription();

    /** Opens a connection with the configured settings, through the compat driver. */
    public Connection getConnection() throws SQLException {
        return getConnection(user, password);
    }

    /** Opens a connection as {@code user}/{@code password}, through the compat driver. */
    public Connection getConnection(String user, String password) throws SQLException {
        Properties info = new Properties();
        if (user != null) {
            info.setProperty("user", user);
        }
        if (password != null) {
            info.setProperty("password", password);
        }
        if (loginTimeout > 0) {
            info.setProperty("loginTimeout", String.valueOf(loginTimeout));
        }
        Connection connection = new org.postgresql.Driver().connect(getUrl(), info);
        if (connection == null) {
            throw new SQLException("Invalid connection URL: " + getUrl());
        }
        return connection;
    }

    // -- Core JavaBean properties ----------------------------------------------------------------

    public String getServerName() {
        return serverNames[0];
    }

    public String[] getServerNames() {
        return serverNames.clone();
    }

    public void setServerName(String serverName) {
        setServerNames(serverName == null ? null : new String[] {serverName});
    }

    public void setServerNames(String[] serverNames) {
        if (serverNames == null || serverNames.length == 0) {
            this.serverNames = new String[] {"localhost"};
            return;
        }
        String[] sanitized = new String[serverNames.length];
        for (int i = 0; i < serverNames.length; i++) {
            String name = serverNames[i];
            sanitized[i] = name == null || name.isEmpty() ? "localhost" : requireHostSyntax(name.trim());
        }
        this.serverNames = sanitized;
    }

    /**
     * Refuses a server name that would end the host part of the URL {@link #getUrl()} renders. The
     * name is spliced in raw, and {@code h/db?sslmode=disable&x=} would otherwise replace the
     * database and swallow the first configured bag property, which can be {@code sslmode}.
     * Brackets and colons stay legal for IPv6 literals.
     */
    private static String requireHostSyntax(String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c <= ' ' || "/?#@&=,%\\".indexOf(c) >= 0) {
                throw new IllegalArgumentException("invalid character in server name: '" + c + "'");
            }
        }
        return name;
    }

    public int getPortNumber() {
        return portNumbers[0];
    }

    public int[] getPortNumbers() {
        return portNumbers.clone();
    }

    public void setPortNumber(int portNumber) {
        setPortNumbers(new int[] {portNumber});
    }

    public void setPortNumbers(int[] portNumbers) {
        if (portNumbers == null || portNumbers.length == 0) {
            portNumbers = new int[] {0};
        }
        this.portNumbers = portNumbers.clone();
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName == null ? "" : databaseName;
    }

    public String getUser() {
        return user;
    }

    public void setUser(String user) {
        this.user = user;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    // -- URL rendering and parsing ---------------------------------------------------------------

    /** Renders the configuration as a pgjdbc-style connection URL. */
    public String getUrl() {
        StringBuilder url = new StringBuilder("jdbc:postgresql://");
        for (int i = 0; i < serverNames.length; i++) {
            if (i > 0) {
                url.append(',');
            }
            url.append(serverNames[i]);
            int port = i < portNumbers.length ? portNumbers[i] : 0;
            if (port != 0) {
                url.append(':').append(port);
            }
        }
        url.append('/').append(encode(databaseName));
        boolean first = true;
        for (String name : properties.stringPropertyNames()) {
            url.append(first ? '?' : '&');
            first = false;
            url.append(encode(name)).append('=').append(encode(properties.getProperty(name)));
        }
        return url.toString();
    }

    /** pgjdbc alias for {@link #getUrl()}. */
    public String getURL() {
        return getUrl();
    }

    /**
     * Replaces the configuration from a pgjdbc-style URL
     * ({@code jdbc:postgresql://host[:port][,host2[:port2]...]/database[?name=value...]}).
     */
    public void setUrl(String url) {
        if (url == null || !url.toLowerCase(java.util.Locale.ROOT).startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException(
                    "URL is not a jdbc:postgresql: URL: " + ConnectionStringRedaction.redactUrl(url));
        }
        String rest = url.substring("jdbc:postgresql:".length());
        String query = null;
        int q = rest.indexOf('?');
        if (q >= 0) {
            query = rest.substring(q + 1);
            rest = rest.substring(0, q);
        }
        if (rest.startsWith("//")) {
            rest = rest.substring(2);
            int slash = rest.indexOf('/');
            String hosts = slash < 0 ? rest : rest.substring(0, slash);
            setDatabaseName(slash < 0 ? "" : decode(rest.substring(slash + 1)));
            // Userinfo, as the core parser accepts it: left in place, user:password@host became
            // part of the server name, or a NumberFormatException quoting the password.
            int at = hosts.indexOf('@');
            if (at >= 0) {
                String userinfo = hosts.substring(0, at);
                hosts = hosts.substring(at + 1);
                int colon = userinfo.indexOf(':');
                if (colon >= 0) {
                    setUser(decode(userinfo.substring(0, colon)));
                    setPassword(decode(userinfo.substring(colon + 1)));
                } else if (!userinfo.isEmpty()) {
                    setUser(decode(userinfo));
                }
            }
            String[] parts = hosts.split(",");
            String[] names = new String[parts.length];
            int[] ports = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i].trim();
                // Split host[:port]; an IPv6 literal is bracketed, so the port colon is after ']'.
                int colon = part.lastIndexOf(':');
                int bracket = part.lastIndexOf(']');
                if (colon > bracket) {
                    names[i] = part.substring(0, colon);
                    ports[i] = parsePort(part.substring(colon + 1));
                } else {
                    names[i] = part;
                    ports[i] = 0;
                }
            }
            setServerNames(names);
            setPortNumbers(ports);
        } else {
            // The short form "jdbc:postgresql:database" targets localhost.
            setServerNames(null);
            setPortNumbers(null);
            setDatabaseName(decode(rest));
        }
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String name = decode(eq < 0 ? pair : pair.substring(0, eq));
                String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
                setProperty(name, value);
            }
        }
    }

    private static int parsePort(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid port number in URL: '" + text + "'");
        }
    }

    /** pgjdbc alias for {@link #setUrl(String)}. */
    public void setURL(String url) {
        setUrl(url);
    }

    // -- The property bag and its named views ----------------------------------------------------

    /**
     * Sets a connection property by its pgjdbc name. The identity properties (user, password,
     * database, host, port) update the corresponding JavaBean fields; everything else lands in the
     * property bag and is carried on the URL.
     */
    public void setProperty(String name, String value) {
        switch (name) {
            case "user" -> setUser(value);
            case "password" -> setPassword(value);
            case "PGDBNAME", "databaseName" -> setDatabaseName(value);
            case "PGHOST", "serverName" -> setServerName(value);
            case "PGPORT", "portNumber" ->
                setPortNumber(value == null || value.isEmpty() ? 0 : Integer.parseInt(value));
            default -> {
                if (value == null) {
                    properties.remove(name);
                } else {
                    properties.setProperty(name, value);
                }
            }
        }
    }

    /** Reads a connection property by its pgjdbc name (bag properties only). */
    public String getProperty(String name) {
        return switch (name) {
            case "user" -> getUser();
            case "password" -> getPassword();
            case "PGDBNAME", "databaseName" -> getDatabaseName();
            case "PGHOST", "serverName" -> getServerName();
            case "PGPORT", "portNumber" -> String.valueOf(getPortNumber());
            default -> properties.getProperty(name);
        };
    }

    public void setProperty(PGProperty property, String value) {
        setProperty(property.getName(), value);
    }

    public String getProperty(PGProperty property) {
        String value = getProperty(property.getName());
        return value != null ? value : property.getDefaultValue();
    }

    private String bagProperty(PGProperty property) {
        return properties.getProperty(property.getName(), property.getDefaultValue());
    }

    public int getPrepareThreshold() {
        return Integer.parseInt(bagProperty(PGProperty.PREPARE_THRESHOLD));
    }

    public void setPrepareThreshold(int prepareThreshold) {
        setProperty("prepareThreshold", String.valueOf(prepareThreshold));
    }

    /** Accepted for pgjdbc compatibility; only protocol version 3 exists. */
    public void setProtocolVersion(int protocolVersion) {
        setProperty("protocolVersion", String.valueOf(protocolVersion));
    }

    public int getProtocolVersion() {
        String value = properties.getProperty("protocolVersion");
        return value == null ? 0 : Integer.parseInt(value);
    }

    public void setDisableColumnSanitiser(boolean disableColumnSanitiser) {
        setProperty("disableColumnSanitiser", String.valueOf(disableColumnSanitiser));
    }

    public boolean isColumnSanitiserDisabled() {
        return Boolean.parseBoolean(bagProperty(PGProperty.DISABLE_COLUMN_SANITISER));
    }

    public void setApplicationName(String applicationName) {
        setProperty("ApplicationName", applicationName);
    }

    public String getApplicationName() {
        return properties.getProperty("ApplicationName");
    }

    public void setCurrentSchema(String currentSchema) {
        setProperty("currentSchema", currentSchema);
    }

    public String getCurrentSchema() {
        return properties.getProperty("currentSchema");
    }

    public void setOptions(String options) {
        setProperty("options", options);
    }

    public String getOptions() {
        return properties.getProperty("options");
    }

    public void setDefaultRowFetchSize(int fetchSize) {
        setProperty("defaultRowFetchSize", String.valueOf(fetchSize));
    }

    public int getDefaultRowFetchSize() {
        return Integer.parseInt(bagProperty(PGProperty.DEFAULT_ROW_FETCH_SIZE));
    }

    public void setConnectTimeout(int connectTimeout) {
        setProperty("connectTimeout", String.valueOf(connectTimeout));
    }

    public int getConnectTimeout() {
        return Integer.parseInt(bagProperty(PGProperty.CONNECT_TIMEOUT));
    }

    public void setSocketTimeout(int socketTimeout) {
        setProperty("socketTimeout", String.valueOf(socketTimeout));
    }

    public int getSocketTimeout() {
        return Integer.parseInt(bagProperty(PGProperty.SOCKET_TIMEOUT));
    }

    public void setSsl(boolean ssl) {
        setProperty("ssl", String.valueOf(ssl));
    }

    public boolean getSsl() {
        return Boolean.parseBoolean(properties.getProperty("ssl"));
    }

    public void setSslMode(String sslMode) {
        setProperty("sslmode", sslMode);
    }

    public String getSslMode() {
        return properties.getProperty("sslmode");
    }

    public void setSslRootCert(String sslRootCert) {
        setProperty("sslrootcert", sslRootCert);
    }

    public String getSslRootCert() {
        return properties.getProperty("sslrootcert");
    }

    public void setSslCert(String sslCert) {
        setProperty("sslcert", sslCert);
    }

    public String getSslCert() {
        return properties.getProperty("sslcert");
    }

    public void setSslKey(String sslKey) {
        setProperty("sslkey", sslKey);
    }

    public String getSslKey() {
        return properties.getProperty("sslkey");
    }

    public void setSslPassword(String sslPassword) {
        setProperty("sslpassword", sslPassword);
    }

    public void setReadOnly(boolean readOnly) {
        setProperty("readOnly", String.valueOf(readOnly));
    }

    public boolean getReadOnly() {
        return Boolean.parseBoolean(properties.getProperty("readOnly"));
    }

    public void setTargetServerType(String targetServerType) {
        setProperty("targetServerType", targetServerType);
    }

    public String getTargetServerType() {
        return properties.getProperty("targetServerType");
    }

    public void setLoadBalanceHosts(boolean loadBalanceHosts) {
        setProperty("loadBalanceHosts", String.valueOf(loadBalanceHosts));
    }

    public boolean getLoadBalanceHosts() {
        return Boolean.parseBoolean(properties.getProperty("loadBalanceHosts"));
    }

    public void setReWriteBatchedInserts(boolean reWriteBatchedInserts) {
        setProperty("reWriteBatchedInserts", String.valueOf(reWriteBatchedInserts));
    }

    public boolean getReWriteBatchedInserts() {
        return Boolean.parseBoolean(properties.getProperty("reWriteBatchedInserts"));
    }

    public void setBinaryTransfer(boolean binaryTransfer) {
        setProperty("binaryTransfer", String.valueOf(binaryTransfer));
    }

    public void setTcpKeepAlive(boolean tcpKeepAlive) {
        setProperty("tcpKeepAlive", String.valueOf(tcpKeepAlive));
    }

    // -- javax.sql.CommonDataSource --------------------------------------------------------------

    @Override
    public PrintWriter getLogWriter() {
        return logWriter;
    }

    @Override
    public void setLogWriter(PrintWriter out) {
        this.logWriter = out;
    }

    @Override
    public void setLoginTimeout(int seconds) {
        this.loginTimeout = seconds;
    }

    @Override
    public int getLoginTimeout() {
        return loginTimeout;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException("java.util.logging is not used by the pg-java driver");
    }

    // -- JNDI (Referenceable) and copy support ---------------------------------------------------

    /** A JNDI {@link Reference} carrying this DataSource's full configuration. */
    @Override
    public Reference getReference() throws NamingException {
        Reference ref = new Reference(getClass().getName(), PGObjectFactory.class.getName(), null);
        ref.add(new StringRefAddr("url", getUrl()));
        if (user != null) {
            ref.add(new StringRefAddr("user", user));
        }
        if (password != null) {
            ref.add(new StringRefAddr("password", password));
        }
        return ref;
    }

    /** Restores the configuration a {@link #getReference()} captured. */
    public void setFromReference(Reference ref) {
        RefAddr url = ref.get("url");
        if (url != null) {
            setUrl((String) url.getContent());
        }
        RefAddr user = ref.get("user");
        if (user != null) {
            setUser((String) user.getContent());
        }
        RefAddr password = ref.get("password");
        if (password != null) {
            setPassword((String) password.getContent());
        }
    }

    /** Copies {@code source}'s full configuration into this DataSource. */
    public void initializeFrom(BaseDataSource source) throws IOException, ClassNotFoundException {
        setUrl(source.getUrl());
        setUser(source.getUser());
        setPassword(source.getPassword());
        setLoginTimeout(source.getLoginTimeout());
    }

    /** Serialization helper for subclasses: writes the full configuration. */
    protected void writeBaseObject(ObjectOutputStream out) throws IOException {
        out.writeObject(serverNames);
        out.writeObject(portNumbers);
        out.writeObject(databaseName);
        out.writeObject(user);
        out.writeObject(password);
        out.writeObject(properties);
        out.writeInt(loginTimeout);
    }

    /** Serialization helper for subclasses: restores what {@link #writeBaseObject} captured. */
    protected void readBaseObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        serverNames = (String[]) in.readObject();
        portNumbers = (int[]) in.readObject();
        databaseName = (String) in.readObject();
        user = (String) in.readObject();
        password = (String) in.readObject();
        properties = (Properties) in.readObject();
        loginTimeout = in.readInt();
    }

    /** The bag properties (everything except the identity fields), for subclasses that forward. */
    protected Map<String, String> bagProperties() {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (String name : properties.stringPropertyNames()) {
            out.put(name, properties.getProperty(name));
        }
        return out;
    }

    private static String encode(String value) {
        // URLEncoder writes a space as '+', which the compat driver's %XX-only decoder (like the
        // core parser's) keeps as a literal '+': options=-c a=b reached the server as "-c+a=b". A
        // literal '+' is already %2B, so every '+' left is a space.
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    /**
     * Decodes a URL component as the compat and core drivers do, so a URL means the same here as on
     * a connect: only {@code %XX} is special, and a {@code +} stays a {@code +} (URLDecoder made it a
     * space).
     */
    private static String decode(String value) {
        try {
            return PercentDecoding.decode(value);
        } catch (PgConfigurationException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
    }

    /**
     * The connection identity as a URL for a native DataSource: every server and its port (a zero
     * port is left out, so the native default applies) and the database. Shared by the pooling and
     * XA compat sources, which used to pass only the first server and port through the native
     * setters and so silently dropped the rest of a multi-host configuration. The server names are
     * validated by {@link #setServerNames}, so they cannot carry URL syntax.
     */
    protected String nativeIdentityUrl() {
        StringBuilder url = new StringBuilder("jdbc:postgresql://");
        for (int i = 0; i < serverNames.length; i++) {
            if (i > 0) {
                url.append(',');
            }
            url.append(serverNames[i]);
            int port = i < portNumbers.length ? portNumbers[i] : 0;
            if (port != 0) {
                url.append(':').append(port);
            }
        }
        return url.append('/').append(encode(databaseName)).toString();
    }

    /** A copy of the property bag, by pgjdbc name, for a subclass that finishes native connections. */
    protected Properties pgjdbcProperties() {
        Properties copy = new Properties();
        copy.putAll(properties);
        return copy;
    }

    /**
     * Hands the bag to {@code sink} as the native driver spells it, after the defaults the compat
     * {@link org.postgresql.Driver} gives every connection. A subclass that builds a native data
     * source instead of going through {@link #getConnection()} -- the pooling and XA sources -- needs
     * this rather than the raw bag: pgjdbc spellings such as {@code requireAuth} and
     * {@code channelBinding} would otherwise reach the native driver as unknown keys and go to the
     * server as startup parameters, unenforced.
     */
    protected void copyNativePropertiesTo(java.util.function.BiConsumer<String, String> sink) throws SQLException {
        Properties translated = CompatDriverHooks.translate(properties);
        // pgjdbc reads no environment and sends a password whenever the server asks; an explicit
        // bag entry still wins.
        if (!translated.containsKey("ignoreEnvironment")) {
            sink.accept("ignoreEnvironment", "true");
        }
        if (!translated.containsKey("allowUnencryptedPasswordAuth")) {
            sink.accept("allowUnencryptedPasswordAuth", "true");
        }
        for (String name : translated.stringPropertyNames()) {
            sink.accept(name, translated.getProperty(name));
        }
    }
}
