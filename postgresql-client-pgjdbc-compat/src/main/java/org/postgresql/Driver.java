package org.postgresql;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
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
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.postgresql.PgPropertyMappings.Mapping;
import org.postgresql.PgPropertyMappings.Support;
import org.postgresql.client.compat.internal.CompatDriverHooks;
import org.postgresql.client.core.PgConfigurationException;
import org.postgresql.client.core.auth.AuthenticationProvider;
import org.postgresql.client.core.internal.jdbc.PercentDecoding;
import org.postgresql.client.jdbc.PgDriver;
import org.postgresql.client.jdbc.SqlExceptionFactoryRegistry;
import org.postgresql.jdbc.PreferQueryMode;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.slf4j.LoggerFactory;

/**
 * A pgjdbc-compatible {@link java.sql.Driver} layered atop the pg-java JDBC driver.
 *
 * <p>This class deliberately lives in the {@code org.postgresql} package and is named
 * {@code Driver} so that code written for pgjdbc -- and eventually the pgjdbc test suite, which
 * references {@code org.postgresql.Driver} directly -- uses it unchanged. It accepts the same
 * {@code jdbc:postgresql:} URLs as pgjdbc, translates pgjdbc connection-property names and values
 * into the spellings the pg-java JDBC driver and core understand (see {@link PgPropertyMappings}),
 * then delegates the actual connection to {@link PgDriver}.
 *
 * <p>Translation policy: a property that maps to a core knob is forwarded (with value translation
 * where pgjdbc and core spell enums differently); a property pg-java emulates (for example
 * {@code readOnly}) is synthesized here; a recognized-but-unsupported property, or an unknown name,
 * is dropped with a one-time warning rather than forwarded as a bogus server runtime parameter.
 *
 * <p>Loading this class deregisters the native {@link PgDriver} (which auto-registers itself for
 * {@code jdbc:postgresql:}) from the {@link DriverManager}, so this compatibility driver is the
 * sole handler for those URLs and pgjdbc property names are always translated. The native driver
 * instance is retained privately for delegation.
 */
public final class Driver implements java.sql.Driver {

    /** Public no-arg constructor, required by the java.sql.Driver ServiceLoader contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public Driver() {}

    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(Driver.class);

    private static final String URL_PREFIX = "jdbc:postgresql:";

    /** Tracks property names already warned about, so each warning is emitted at most once. */
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    /** The native driver, used for delegation. Initialized before the static block runs. */
    private static final PgDriver NATIVE = new PgDriver();

    /**
     * The currently registered compat driver instance, or {@code null} if deregistered. {@code volatile}
     * so a concurrent {@link #isRegistered()} observes the latest register/deregister write; registration
     * itself is idempotent and normally runs once from the static initializer.
     */
    private static volatile Driver registeredDriver;

    static {
        CompatDriverHooks.install(new CompatDriverHooks.Hooks() {
            @Override
            public Properties translate(Properties pgjdbcProperties) throws SQLException {
                return translateProperties(pgjdbcProperties);
            }

            @Override
            public Connection finishConnection(Connection nativeConnection, Properties pgjdbcProperties)
                    throws SQLException {
                return Driver.finishConnection(nativeConnection, null, pgjdbcProperties);
            }
        });
        // Fail fast if the real pgjdbc is co-present (ADR-0015): two org.postgresql.Driver definitions
        // on one classpath have undefined resolution order, so no arbitration can make it safe.
        Optional<List<URL>> definitions = driverClassResources(Driver.class.getClassLoader());
        if (definitions.isPresent()) {
            requireSinglePostgresqlDriver(definitions.get());
        } else {
            // Do not block startup on the safety check, but do not skip it silently either: a
            // duplicate pgjdbc jar would now go undetected.
            LOG.warn("pgjdbc compat: could not enumerate org.postgresql.Driver definitions on the classpath;"
                    + " the check for a co-present pgjdbc jar (ADR-0015) was skipped");
        }
        try {
            // The PSQLException factory is installed lazily on the first compat connection, NOT here:
            // it is a JVM-global that flattens the native driver's java.sql SQLException subtypes, so
            // merely having this class on the classpath (loaded by DriverManager's ServiceLoader scan)
            // must not poison a native pg-java user's exceptions (analysis-013 A12-M13).
            register();
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The classpath URLs defining {@code org.postgresql.Driver}; {@code >1} means a duplicate jar. */
    static Optional<List<URL>> driverClassResources(ClassLoader loader) {
        List<URL> urls = new ArrayList<>();
        try {
            Enumeration<URL> found = loader.getResources("org/postgresql/Driver.class");
            while (found.hasMoreElements()) {
                urls.add(found.nextElement());
            }
        } catch (IOException e) {
            return Optional.empty(); // cannot enumerate; the caller says so
        }
        return Optional.of(urls);
    }

    /**
     * Fails fast (ADR-0015) when more than one {@code org.postgresql.Driver} is on the classpath -- the
     * compat shim plus the real pgjdbc -- since duplicate {@code org.postgresql.*} trees resolve in an
     * undefined order. A test seam; the message says to remove one jar.
     */
    static void requireSinglePostgresqlDriver(List<URL> driverClassResources) {
        if (driverClassResources.size() > 1) {
            throw new IllegalStateException(
                    "Multiple org.postgresql.Driver definitions are on the classpath: " + driverClassResources
                            + ". The pg-java pgjdbc-compat shim and the real pgjdbc cannot coexist"
                            + " (duplicate org.postgresql.* trees have undefined resolution order); remove one jar.");
        }
    }

    /**
     * Registers this compatibility driver as the sole handler for {@code jdbc:postgresql:} URLs,
     * deregistering the native {@link PgDriver} (which auto-registers itself) so pgjdbc property
     * names are always translated before reaching core. Idempotent.
     */
    public static void register() throws SQLException {
        if (isRegistered()) {
            return;
        }
        // Loading PgDriver auto-registered it for jdbc:postgresql; remove every such registration.
        Enumeration<java.sql.Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            java.sql.Driver driver = drivers.nextElement();
            if (driver instanceof PgDriver) {
                DriverManager.deregisterDriver(driver);
            }
        }
        Driver driver = new Driver();
        DriverManager.registerDriver(driver);
        registeredDriver = driver;
    }

    /**
     * Installs the process-wide PSQLException factory (H3, N4.1) so core server errors map to
     * {@link PSQLException}. Called on the first compat connection rather than at class-load, so
     * merely having this class on the classpath does not flatten a native pg-java user's exception
     * subtypes (A12-M13). Idempotent (the factory is a single global).
     */
    static void installExceptionFactory() {
        SqlExceptionFactoryRegistry.install(PSQLException::from);
    }

    /** Deregisters the compatibility driver from the {@link DriverManager}. */
    public static void deregister() throws SQLException {
        if (registeredDriver == null) {
            throw new IllegalStateException(
                    "Driver is not registered (or it has not been registered using Driver.register() method)");
        }
        DriverManager.deregisterDriver(registeredDriver);
        registeredDriver = null;
    }

    /** Whether the compatibility driver is currently registered. */
    public static boolean isRegistered() {
        return registeredDriver != null;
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
        // Route pg-java server errors through PSQLException so ported pgjdbc code's
        // `catch (PSQLException)` / getServerErrorMessage() works (H3, N4.1). Installed here, on the
        // first actual compat connection, rather than at class-load: the app is now genuinely using
        // the compat layer, so taking over the process-wide mapping is expected (A12-M13).
        installExceptionFactory();
        try {
            return connectAccepted(url, info);
        } catch (PgConfigurationException e) {
            // A malformed %-escape in the URL, found before the native driver (which wraps its own).
            throw new PSQLException(e.getMessage(), PSQLState.INVALID_PARAMETER_VALUE, e);
        }
    }

    private Connection connectAccepted(String url, Properties info) throws SQLException {
        // authenticationPluginClassName is handled here (emulated): instantiate it, adapt a pgjdbc
        // AuthenticationPlugin to the core seam, and pass it to the native driver programmatically
        // rather than forwarding the name as a connection-string key.
        AuthenticationProvider provider =
                AuthenticationPlugins.load(rawProperty(url, info, "authenticationPluginClassName"));
        Properties nativeProps = translateProperties(info);
        // We are intentionally delegating to the native driver over the shared jdbc:postgresql: scheme,
        // so force it to claim that scheme rather than yield to another org.postgresql.Driver -- which,
        // under the default auto policy, is this very compat driver (ADR-0015). Without this the native
        // connect() would decline (return null) and we would wrap a null connection. The native driver
        // strips this JDBC-only key before it reaches core.
        nativeProps.setProperty("claimPostgresqlScheme", "always");
        // pgjdbc reads no PG* environment, so neither does its drop-in: inheriting PGSSLMODE or
        // PGSSLROOTCERT from an environment the application does not control would change a
        // connection's security on a jar swap, which is the one thing a drop-in must not do. An
        // application that explicitly asks for the libpq behavior still gets it.
        if (rawProperty(url, info, "ignoreEnvironment") == null) {
            nativeProps.setProperty("ignoreEnvironment", "true");
        }
        // Likewise for the plaintext-credential gate: pgjdbc sends a cleartext password or MD5
        // digest whenever the server asks for one, so a drop-in that refused would break ported
        // applications on a jar swap rather than on a decision anyone made. Naming the property
        // opts into the native driver's refusal.
        if (rawProperty(url, info, "allowUnencryptedPasswordAuth") == null) {
            nativeProps.setProperty("allowUnencryptedPasswordAuth", "true");
        }
        return finishConnection(NATIVE.connect(translateUrl(url), nativeProps, provider), url, info);
    }

    /**
     * The steps every compat connection gets once the native driver has connected it: the emulated
     * {@code readOnly}, then the pgjdbc vendor-extension ring (N4.3) so {@code unwrap(PGConnection.class)}
     * and casts work. Also applied by the pooling and XA sources to each logical handle.
     */
    static Connection finishConnection(Connection connection, String url, Properties info) throws SQLException {
        if (isTruthy(rawProperty(url, info, "readOnly"))) {
            connection.setReadOnly(true);
        }
        return CompatConnections.wrap(connection, vendorSettings(url, info));
    }

    /** Seeds the connection's pgjdbc vendor state from the requested connection properties. */
    private static VendorSettings vendorSettings(String url, Properties info) {
        VendorSettings settings = VendorSettings.defaults();
        String mode = rawProperty(url, info, "preferQueryMode");
        if (mode != null) {
            settings.preferQueryMode = PreferQueryMode.of(mode);
        }
        // BaseTest4's binaryMode=FORCE sets -1 through exactly this path.
        int requestedThreshold = intProperty(url, info, "prepareThreshold", settings.prepareThreshold);
        settings.prepareThreshold = VendorSettings.normalizePrepareThreshold(requestedThreshold);
        settings.defaultFetchSize = intProperty(url, info, "defaultRowFetchSize", settings.defaultFetchSize);
        String logDetail = rawProperty(url, info, "logServerErrorDetail");
        if (logDetail != null) {
            settings.logServerErrorDetail = Boolean.parseBoolean(logDetail.trim());
        }
        return settings;
    }

    private static int intProperty(String url, Properties info, String name, int fallback) {
        String value = rawProperty(url, info, name);
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback; // the native driver reports the malformed value; the vendor view keeps its default
        }
    }

    // -- Translation ---------------------------------------------------------------------------

    /**
     * Translates an ordered map of pgjdbc property name/value pairs into core parameters, applying
     * the {@link PgPropertyMappings} table: rename + value-map for {@code MAPPED}, synthesize for
     * {@code EMULATED}, warn-and-drop for {@code UNSUPPORTED} and unknown names. Used by both the
     * URL and {@code Properties} paths so they cannot diverge.
     *
     * <p>An unsupported property whose value states a security requirement is the exception: it is
     * rejected rather than dropped, so the connection cannot come up weaker than the caller asked
     * for.
     */
    private static LinkedHashMap<String, String> translate(LinkedHashMap<String, String> pgPairs) throws PSQLException {
        LinkedHashMap<String, String> coreParams = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : pgPairs.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            Mapping mapping = PgPropertyMappings.get(name);
            if (mapping == null) {
                warnOnce(name, "unknown pgjdbc connection property; ignoring");
                continue;
            }
            if (mapping.support() == Support.UNSUPPORTED) {
                rejectUnsupportedRequirement(name, value);
                warnOnce(name, "connection property is not supported by pg-java; ignoring");
                continue;
            }
            if (mapping.support() == Support.EMULATED) {
                // readOnly is applied post-connect in connect(); nothing to forward here.
                continue;
            }
            // MAPPED.
            coreParams.put(mapping.coreName(), mapping.mapValue(value));
        }
        return coreParams;
    }

    /**
     * Returns a copy of {@code info} with pgjdbc property names/values translated to core
     * spellings. Properties that are unsupported or unknown are dropped with a one-time warning,
     * except for the ones that fail closed (see {@link #translate}).
     */
    static Properties translateProperties(Properties info) throws PSQLException {
        Properties out = new Properties();
        if (info == null) {
            return out;
        }
        LinkedHashMap<String, String> pairs = new LinkedHashMap<>();
        for (String name : info.stringPropertyNames()) {
            String value = info.getProperty(name);
            if (value != null) {
                pairs.put(name, value);
            }
        }
        for (Map.Entry<String, String> e : translate(pairs).entrySet()) {
            out.setProperty(e.getKey(), e.getValue());
        }
        return out;
    }

    /**
     * Rewrites a pgjdbc URL into one the native driver understands: the base (scheme, host, port,
     * database) is preserved and the query-string parameters are translated by name and value.
     * Query values are percent-decoded before translation and re-encoded on output, so the URL and
     * {@code Properties} paths share one translation routine.
     */
    static String translateUrl(String url) throws PSQLException {
        int question = url.indexOf('?');
        if (question < 0) {
            return url;
        }
        String base = url.substring(0, question);
        StringBuilder out = new StringBuilder(base);
        char separator = '?';
        for (Map.Entry<String, String> e : translate(queryParameters(url)).entrySet()) {
            out.append(separator).append(e.getKey()).append('=').append(encode(e.getValue()));
            separator = '&';
        }
        return out.toString();
    }

    /**
     * Rejects an unsupported property whose value demands a security property rather than
     * expressing a preference. {@code gssEncMode=require} is the only such drop today: silently
     * ignoring it hands the caller a connection with no GSSAPI transport encryption at all, which
     * is the failure direction a "require" must never take. {@code service} is refused too: the
     * entry may carry sslmode or other settings the connection would otherwise run without. Every
     * other unsupported property degrades to a warning because dropping it cannot weaken the
     * connection.
     */
    private static void rejectUnsupportedRequirement(String name, String value) throws PSQLException {
        if ("service".equals(name) && value != null && !value.isBlank()) {
            throw new PSQLException(
                    "service=" + value + " is not supported: pg-java does not read pg_service.conf, and"
                            + " connecting without the entry could drop settings such as sslmode. Put the"
                            + " entry's settings in the URL instead.",
                    PSQLState.CONNECTION_REJECTED);
        }
        if ("gssEncMode".equals(name) && value != null && "require".equalsIgnoreCase(value.trim())) {
            throw new PSQLException(
                    "gssEncMode=require demands GSSAPI transport encryption, which pg-java does not"
                            + " implement (ADR-0004). Refusing to connect unencrypted instead of ignoring the"
                            + " requirement: use sslmode=verify-full for an encrypted, authenticated connection,"
                            + " or remove gssEncMode.",
                    PSQLState.CONNECTION_REJECTED);
        }
    }

    private static void warnOnce(String name, String message) {
        if (WARNED.add(name)) {
            LOG.warn("pgjdbc compat: {} ({})", message, name);
        }
    }

    /**
     * The URL's query parameters, keys and values percent-decoded, as the core parser and
     * {@link #parseURL} read them. A repeated key keeps its last value. Both
     * the translation and {@link #rawProperty} read this one map: they used to parse separately, one
     * first-wins and the other last-wins, so {@code readOnly=false&readOnly=true} meant one thing to
     * the connection and the opposite to the emulated read-only switch.
     */
    private static LinkedHashMap<String, String> queryParameters(String url) {
        LinkedHashMap<String, String> pairs = new LinkedHashMap<>();
        int question = url.indexOf('?');
        if (question < 0) {
            return pairs;
        }
        for (String pair : url.substring(question + 1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = decode(eq < 0 ? pair : pair.substring(0, eq));
            String value = eq < 0 ? "" : decode(pair.substring(eq + 1));
            pairs.put(name, value);
        }
        return pairs;
    }

    /** Reads a raw (untranslated) property value from the URL query or {@code Properties}. */
    static String rawProperty(String url, Properties info, String name) {
        if (url != null) {
            Map<String, String> query = queryParameters(url);
            if (query.containsKey(name)) {
                return query.get(name);
            }
        }
        return info == null ? null : info.getProperty(name);
    }

    /** A boolean-ish value; an empty value (a bare flag) counts as true, like libpq/core. */
    private static boolean isTruthy(String value) {
        if (value == null) {
            return false;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        return v.isEmpty() || v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("on");
    }

    // -- Percent-coding (RFC 3986 unreserved set), decoding shared with core. --

    private static String decode(String s) {
        return PercentDecoding.decode(s);
    }

    private static String encode(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            boolean unreserved = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-'
                    || c == '_'
                    || c == '.'
                    || c == '~';
            if (unreserved) {
                out.append((char) c);
            } else {
                out.append('%').append(String.format(Locale.ROOT, "%02X", c));
            }
        }
        return out.toString();
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        // Report the pgjdbc property names this driver actually honors (mapped or emulated).
        List<DriverPropertyInfo> props = new ArrayList<>();
        for (Mapping mapping : PgPropertyMappings.all().values()) {
            if (mapping.support() == Support.UNSUPPORTED) {
                continue;
            }
            String current = info == null ? null : info.getProperty(mapping.pgName());
            DriverPropertyInfo prop =
                    new DriverPropertyInfo(mapping.pgName(), current != null ? current : mapping.defaultValue());
            prop.description = mapping.description();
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

    /**
     * The connection properties a pgjdbc URL carries, layered over {@code defaults}: the host, port
     * and database name under {@code PGHOST}/{@code PGPORT}/{@code PGDBNAME}, plus every query
     * parameter under its own name. Returns null when {@code url} is not a PostgreSQL URL, which is
     * how ported code (and pgjdbc's own {@code acceptsURL}) tests one.
     *
     * <p>Property names are left in pgjdbc's spelling rather than translated to the native driver's:
     * a caller reading this map is asking what the URL said, not what the driver will do with it.
     * Values are URL-decoded. A missing host defaults to {@code localhost} and a missing port to
     * {@code 5432}, as libpq and pgjdbc both do.
     */
    public static Properties parseURL(String url, Properties defaults) {
        if (url == null || !url.toLowerCase(Locale.ROOT).startsWith(URL_PREFIX)) {
            return null;
        }
        Properties parsed = new Properties();
        if (defaults != null) {
            for (String name : defaults.stringPropertyNames()) {
                parsed.setProperty(name, defaults.getProperty(name));
            }
        }
        int question = url.indexOf('?');
        String authorityAndPath = url.substring(URL_PREFIX.length(), question < 0 ? url.length() : question);
        if (question >= 0) {
            for (String pair : url.substring(question + 1).split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String name = eq < 0 ? pair : pair.substring(0, eq);
                try {
                    parsed.setProperty(decode(name), eq < 0 ? "" : decode(pair.substring(eq + 1)));
                } catch (PgConfigurationException e) {
                    return null; // a malformed %-escape makes the URL unacceptable, like a bad port
                }
            }
        }
        try {
            return parseAuthority(authorityAndPath, parsed) ? parsed : null;
        } catch (PgConfigurationException e) {
            return null;
        }
    }

    /**
     * Fills in host, port and database from the {@code //host:port/database} form (or the bare
     * {@code database} form, which means the local server). Returns false for a malformed port,
     * which is what makes the whole URL unacceptable rather than partly understood.
     */
    private static boolean parseAuthority(String authorityAndPath, Properties parsed) {
        String host = "localhost";
        String port = "5432";
        String database;
        if (authorityAndPath.startsWith("//")) {
            String rest = authorityAndPath.substring(2);
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            database = slash < 0 ? "" : rest.substring(slash + 1);
            // A bracketed IPv6 literal keeps its colons; only a colon after the closing bracket,
            // or in a plain host, separates the port.
            int colon =
                    authority.startsWith("[") ? authority.indexOf(':', authority.indexOf(']')) : authority.indexOf(':');
            if (colon >= 0) {
                port = authority.substring(colon + 1);
                authority = authority.substring(0, colon);
                try {
                    int value = Integer.parseInt(port);
                    if (value < 1 || value > 65535) {
                        return false;
                    }
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            if (!authority.isEmpty()) {
                host = authority;
            }
        } else {
            database = authorityAndPath;
        }
        parsed.setProperty(PGProperty.PG_HOST.getName(), decode(host));
        parsed.setProperty(PGProperty.PG_PORT.getName(), port);
        parsed.setProperty(PGProperty.PG_DBNAME.getName(), decode(database));
        return true;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        // The driver logs via SLF4J, not java.util.logging.
        throw new SQLFeatureNotSupportedException("java.util.logging is not used; logging is via SLF4J");
    }
}
