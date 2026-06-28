package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.ConnectionStringParser;
import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnectionConfig;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * The JDBC {@link Driver} for pg-java (C23.3).
 *
 * <p>Accepts {@code jdbc:postgresql:} (and {@code jdbc:postgres:}) URLs. The URL and the supplied
 * {@link Properties} are folded into a single core connection string and handed to
 * {@link ConnectionStringParser}, so the JDBC layer reuses all of core's property handling and
 * secret boundary (ADR-0010). URL-supplied values win over {@code Properties} of the same name.
 *
 * <p>The driver auto-registers with the {@link DriverManager} when this class is loaded.
 */
public final class PgDriver implements Driver {

    private static final String[] URL_PREFIXES = {"jdbc:postgresql:", "jdbc:postgres:"};

    /** Property names that need translation to the core connection-string spelling. */
    private static final Map<String, String> PROPERTY_RENAMES = Map.of("ApplicationName", "application_name");

    static {
        try {
            DriverManager.registerDriver(new PgDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public boolean acceptsURL(String url) {
        return matchingPrefix(url) != null;
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        String prefix = matchingPrefix(url);
        if (prefix == null) {
            return null; // not our URL: let the next driver try (JDBC contract)
        }
        PgConnectionConfig config = buildConfig(url, info == null ? new Properties() : info);
        try {
            CoreConnection core = PgConnections.connect(config);
            return new PgConnection(core, config);
        } catch (PgException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /** Builds a core config by merging the URL (higher precedence) with the supplied properties. */
    private static PgConnectionConfig buildConfig(String url, Properties info) throws SQLException {
        StringBuilder uri = new StringBuilder(normalizeUri(url.substring("jdbc:".length())));
        char separator = uri.indexOf("?") >= 0 ? '&' : '?';
        for (String name : info.stringPropertyNames()) {
            String value = info.getProperty(name);
            if (value == null) {
                continue;
            }
            String key = PROPERTY_RENAMES.getOrDefault(name, name);
            uri.append(separator).append(encode(key)).append('=').append(encode(value));
            separator = '&';
        }
        try {
            return ConnectionStringParser.parse(uri.toString());
        } catch (PgException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /**
     * Normalizes the JDBC subname (everything after {@code jdbc:}) into a connection string the core
     * parser understands. The full URI forms pass through unchanged; the host-less short forms
     * ({@code postgresql:dbname}) become {@code postgresql:///dbname} so core supplies the host.
     */
    private static String normalizeUri(String coreString) {
        String lower = coreString.toLowerCase(Locale.ROOT);
        if (lower.startsWith("postgresql://") || lower.startsWith("postgres://")) {
            return coreString;
        }
        int colon = coreString.indexOf(':'); // the scheme colon: postgresql:... / postgres:...
        String rest = colon >= 0 ? coreString.substring(colon + 1) : "";
        String db = rest.startsWith("/") ? rest.substring(1) : rest;
        return "postgresql:///" + db;
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        List<DriverPropertyInfo> props = new ArrayList<>();
        props.add(property("user", info, "The database user to connect as."));
        props.add(property("password", info, "The user's password."));
        props.add(property("ssl", info, "Whether to require a validated TLS connection."));
        DriverPropertyInfo sslmode = property("sslmode", info, "TLS policy.");
        sslmode.choices = new String[] {"disable", "allow", "prefer", "require", "verify-ca", "verify-full"};
        props.add(sslmode);
        props.add(property("application_name", info, "The reported application_name."));
        props.add(property("prepareThreshold", info, "Executions before a statement is server-prepared."));
        DriverPropertyInfo queryMode = property("preferQueryMode", info, "Query protocol preference.");
        queryMode.choices = new String[] {"simple", "extended", "extendedForPrepared", "extendedCacheEverything"};
        props.add(queryMode);
        props.add(property("defaultRowFetchSize", info, "Default fetch size for parameterized queries."));
        return props.toArray(new DriverPropertyInfo[0]);
    }

    private static DriverPropertyInfo property(String name, Properties info, String description) {
        DriverPropertyInfo prop = new DriverPropertyInfo(name, info == null ? null : info.getProperty(name));
        prop.description = description;
        return prop;
    }

    @Override
    public int getMajorVersion() {
        return 0;
    }

    @Override
    public int getMinorVersion() {
        return 1;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        // The driver logs via SLF4J, not java.util.logging.
        throw new SQLFeatureNotSupportedException("java.util.logging is not used; logging is via SLF4J");
    }

    private static String matchingPrefix(String url) {
        if (url == null) {
            return null;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        for (String prefix : URL_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return prefix;
            }
        }
        return null;
    }

    /** Percent-encodes a value so it survives the core parser's {@code %XX}-only decoding. */
    private static String encode(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-'
                    || c == '.'
                    || c == '_'
                    || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(Character.forDigit(c >> 4, 16)).append(Character.forDigit(c & 0xF, 16));
            }
        }
        return out.toString();
    }
}
