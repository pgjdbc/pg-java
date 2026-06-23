package org.postgresql;

import com.jackdb.pgjava.jdbc.PgDriver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * A pgjdbc-compatible {@link java.sql.Driver} layered atop the pg-java JDBC driver.
 *
 * <p>This class deliberately lives in the {@code org.postgresql} package and is named
 * {@code Driver} so that code written for pgjdbc -- and eventually the pgjdbc test suite, which
 * references {@code org.postgresql.Driver} directly -- uses it unchanged. It accepts the same
 * {@code jdbc:postgresql:} URLs as pgjdbc, translates pgjdbc connection-property names into the
 * spellings the pg-java JDBC driver and core understand, then delegates the actual connection to
 * {@link PgDriver}. Support for properties is added incrementally; see {@link #PGJDBC_TO_CORE}.
 *
 * <p>Loading this class deregisters the native {@link PgDriver} (which auto-registers itself for
 * {@code jdbc:postgresql:}) from the {@link DriverManager}, so this compatibility driver is the
 * sole handler for those URLs and pgjdbc property names are always translated. The native driver
 * instance is retained privately for delegation.
 */
public final class Driver implements java.sql.Driver {

    private static final String URL_PREFIX = "jdbc:postgresql:";

    /**
     * Maps pgjdbc connection-property names to the names the pg-java JDBC driver and core parser
     * accept. Many pgjdbc names (for example {@code preferQueryMode}, {@code prepareThreshold})
     * are already understood verbatim by core and map to themselves; others are renamed to the
     * libpq/core spelling. Properties not listed here are not yet supported and are dropped during
     * translation rather than forwarded as bogus server runtime parameters. This table grows as
     * more properties are implemented.
     */
    static final Map<String, String> PGJDBC_TO_CORE = Map.ofEntries(
            Map.entry("user", "user"),
            Map.entry("password", "password"),
            Map.entry("PGDBNAME", "dbname"),
            Map.entry("PGHOST", "host"),
            Map.entry("PGPORT", "port"),
            Map.entry("ssl", "ssl"),
            Map.entry("sslmode", "sslmode"),
            Map.entry("sslrootcert", "sslrootcert"),
            Map.entry("sslcert", "sslcert"),
            Map.entry("sslkey", "sslkey"),
            Map.entry("sslpassword", "sslpassword"),
            Map.entry("ApplicationName", "application_name"),
            Map.entry("applicationName", "application_name"),
            Map.entry("connectTimeout", "connect_timeout"),
            Map.entry("channelBinding", "channel_binding"),
            Map.entry("preferQueryMode", "preferQueryMode"),
            Map.entry("defaultRowFetchSize", "defaultRowFetchSize"),
            Map.entry("prepareThreshold", "prepareThreshold"),
            Map.entry("preparedStatementCacheQueries", "preparedStatementCacheQueries"),
            Map.entry("autosave", "autosave"),
            Map.entry("targetServerType", "targetServerType"),
            Map.entry("loadBalanceHosts", "loadBalanceHosts"),
            Map.entry("options", "options"));

    /** The native driver, used for delegation. Initialized before the static block runs. */
    private static final PgDriver NATIVE = new PgDriver();

    static {
        try {
            // Loading PgDriver above auto-registered it for jdbc:postgresql. Remove every such
            // registration so this compatibility driver is the only handler for those URLs and
            // pgjdbc property names are always translated before reaching core.
            Enumeration<java.sql.Driver> drivers = DriverManager.getDrivers();
            while (drivers.hasMoreElements()) {
                java.sql.Driver driver = drivers.nextElement();
                if (driver instanceof PgDriver) {
                    DriverManager.deregisterDriver(driver);
                }
            }
            DriverManager.registerDriver(new Driver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.toLowerCase(Locale.ROOT).startsWith(URL_PREFIX);
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null; // not our URL: let the next driver try (JDBC contract)
        }
        return NATIVE.connect(translateUrl(url), translateProperties(info));
    }

    /**
     * Rewrites a pgjdbc URL into one the native driver understands: the base (scheme, host,
     * port, database) is preserved and only the query-string parameter names are translated.
     * Unsupported parameters are dropped; values are left verbatim so any percent-encoding is
     * preserved for core's decoder.
     */
    static String translateUrl(String url) {
        int question = url.indexOf('?');
        if (question < 0) {
            return url;
        }
        String base = url.substring(0, question);
        String query = url.substring(question + 1);
        StringBuilder out = new StringBuilder(base);
        char separator = '?';
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq);
            String core = PGJDBC_TO_CORE.get(name);
            if (core == null) {
                continue; // unsupported pgjdbc parameter; drop it
            }
            out.append(separator).append(core);
            if (eq >= 0) {
                out.append('=').append(pair.substring(eq + 1));
            }
            separator = '&';
        }
        return out.toString();
    }

    /**
     * Returns a copy of {@code info} with pgjdbc property names translated to core spellings.
     * Properties not in {@link #PGJDBC_TO_CORE} are dropped rather than forwarded.
     */
    static Properties translateProperties(Properties info) {
        Properties out = new Properties();
        if (info == null) {
            return out;
        }
        for (String name : info.stringPropertyNames()) {
            String core = PGJDBC_TO_CORE.get(name);
            if (core == null) {
                continue; // unsupported pgjdbc property; drop it
            }
            String value = info.getProperty(name);
            if (value != null) {
                out.setProperty(core, value);
            }
        }
        return out;
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        // Report the pgjdbc property names this driver currently understands.
        Map<String, String> descriptions = new LinkedHashMap<>();
        descriptions.put("user", "The database user to connect as.");
        descriptions.put("password", "The user's password.");
        descriptions.put("ssl", "Whether to use a TLS connection.");
        descriptions.put("sslmode", "TLS policy: disable, allow, prefer, require, verify-ca, verify-full.");
        descriptions.put("ApplicationName", "The reported application_name.");
        descriptions.put("connectTimeout", "Connection establishment timeout, in seconds.");
        descriptions.put("preferQueryMode", "Query protocol preference.");
        descriptions.put("prepareThreshold", "Executions before a statement is server-prepared.");
        descriptions.put("defaultRowFetchSize", "Default fetch size for parameterized queries.");

        List<DriverPropertyInfo> props = new ArrayList<>();
        for (Map.Entry<String, String> entry : descriptions.entrySet()) {
            DriverPropertyInfo prop =
                    new DriverPropertyInfo(entry.getKey(), info == null ? null : info.getProperty(entry.getKey()));
            prop.description = entry.getValue();
            props.add(prop);
        }
        return props.toArray(new DriverPropertyInfo[0]);
    }

    @Override
    public int getMajorVersion() {
        return NATIVE.getMajorVersion();
    }

    @Override
    public int getMinorVersion() {
        return NATIVE.getMinorVersion();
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
}
