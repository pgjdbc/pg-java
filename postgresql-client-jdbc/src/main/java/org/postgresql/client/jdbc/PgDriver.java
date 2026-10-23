package org.postgresql.client.jdbc;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnectionListener;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.auth.AuthenticationProvider;
import org.postgresql.client.core.auth.StandardAuthenticator;
import org.postgresql.client.core.internal.jdbc.ConnectionStringParser;
import org.postgresql.client.core.internal.jdbc.PercentDecoding;
import org.postgresql.client.jdbc.batch.BatchArrayRewriter;
import org.postgresql.client.jdbc.batch.BatchArrayRewriters;
import org.postgresql.client.jdbc.batch.BatchRewriteSetting;
import org.postgresql.client.jdbc.batch.BatchValuesRewriter;
import org.postgresql.client.jdbc.batch.BatchValuesRewriters;
import org.postgresql.client.jdbc.batch.InsertArrayRewriter;
import org.postgresql.client.jdbc.batch.InsertMultiValuesRewriter;
import org.slf4j.LoggerFactory;

/**
 * The JDBC {@link Driver} for pg-java (C23.3).
 *
 * <p>Accepts the native {@code jdbc:pg:} scheme (ADR-0015; its canonical, unambiguous scheme) and
 * the legacy {@code jdbc:postgresql:} (and {@code jdbc:postgres:}) scheme shared with pgjdbc. The
 * URL and the supplied {@link Properties} are folded into a single core connection string and
 * handed to {@link ConnectionStringParser}, so the JDBC layer reuses all of core's property
 * handling and secret boundary (ADR-0010). URL-supplied values win over {@code Properties} of the
 * same name.
 *
 * <p>The driver auto-registers with the {@link DriverManager} when this class is loaded, unless
 * {@code postgresql.client.jdbc.autoRegister=false}; {@link #register()} / {@link #deregister()} give explicit
 * control (pgjdbc parity).
 */
public final class PgDriver implements Driver {

    /** Public no-arg constructor, required by the java.sql.Driver ServiceLoader contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public PgDriver() {}

    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(PgDriver.class);

    /** The native driver's canonical scheme (ADR-0015): accepted unconditionally, owned by no one else. */
    private static final String NATIVE_PREFIX = "jdbc:pg:";

    /** The legacy scheme shared with pgjdbc and the compat shim. */
    private static final String[] LEGACY_PREFIXES = {"jdbc:postgresql:", "jdbc:postgres:"};

    /** The org.postgresql.Driver the native driver yields the legacy scheme to under {@code auto}. */
    private static final String POSTGRESQL_DRIVER_CLASS = "org.postgresql.Driver";

    /** Controls whether the native driver claims the legacy {@code jdbc:postgresql:} scheme (ADR-0015). */
    private static final String CLAIM_SCHEME_PROPERTY = "claimPostgresqlScheme";

    private static final String CLAIM_SCHEME_SYSTEM_PROPERTY = "postgresql.client.claimPostgresqlScheme";

    /** One-shot latch so the "yielding the legacy scheme" WARN is logged at most once per JVM. */
    private static final AtomicBoolean YIELD_WARNED = new AtomicBoolean(false);

    /** Property names that need translation to the core connection-string spelling. */
    private static final Map<String, String> PROPERTY_RENAMES = Map.of("ApplicationName", "application_name");

    /**
     * Names a class supplying credentials at connect time (an {@link AuthenticationProvider}). It is
     * consumed by the JDBC layer -- instantiated and passed to core programmatically -- and never
     * forwarded to the core parser as a connection-string key.
     *
     * <p><b>Trust boundary (N2.9).</b> The named class is loaded and its constructor runs with the
     * driver's privileges, so this property is <em>trusted-equivalent-to-code</em>: it must never be
     * derived from untrusted input. For that reason the driver accepts it only from the programmatic
     * {@link Properties}, never from the URL query string (a name arriving in the URL is ignored and
     * stripped before the string reaches the core parser). A provider that mints a bearer token
     * (as opposed to a reusable password) should inspect {@link AuthenticationProvider} /
     * {@code context.isTls()} and refuse a non-TLS connection.
     */
    private static final String AUTH_PLUGIN_PROPERTY = "authenticationPluginClassName";

    /**
     * Opts into batch execution via array-parameter rewriting (ADR-0014). Consumed by the JDBC layer
     * (resolved to a {@link BatchArrayRewriter} and used by {@code executeBatch}); it is a JDBC-only
     * knob and is never forwarded to the core parser, which would otherwise treat an unknown key as a
     * server runtime parameter and fail the connection.
     */
    private static final String REWRITE_BATCH_PROPERTY = "rewriteBatchUsingArrays";

    /**
     * Opts into batch execution via multi-row {@code VALUES} rewriting (ADR-0016), the faithful analogue
     * of pgjdbc's {@code reWriteBatchedInserts}. Like {@link #REWRITE_BATCH_PROPERTY} it is a JDBC-only
     * knob consumed by the JDBC layer and never forwarded to the core parser.
     */
    private static final String REWRITE_BATCH_MULTIVALUES_PROPERTY = "rewriteBatchUsingMultipleValues";

    /** Properties consumed by the JDBC layer and never forwarded as core connection-string keys. */
    private static final java.util.Set<String> JDBC_ONLY_PROPERTIES = java.util.Set.of(
            AUTH_PLUGIN_PROPERTY, REWRITE_BATCH_PROPERTY, REWRITE_BATCH_MULTIVALUES_PROPERTY, CLAIM_SCHEME_PROPERTY);

    /** Guards the one-time warning emitted when both batch-rewrite properties are enabled at once. */
    private static final java.util.concurrent.atomic.AtomicBoolean SUPERSEDE_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** System property; {@code =false} suppresses auto-registration at class load (ADR-0015). */
    private static final String AUTO_REGISTER_PROPERTY = "postgresql.client.jdbc.autoRegister";

    /** The instance registered by {@link #register()}, so {@link #deregister()} removes exactly it. */
    private static volatile PgDriver registeredDriver;

    static {
        if (autoRegisterEnabled()) {
            try {
                register();
            } catch (SQLException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    /**
     * Registers a single {@code PgDriver} instance with the {@link DriverManager} (pgjdbc parity).
     * Called automatically at class load unless {@code postgresql.client.jdbc.autoRegister=false}. Throws if a
     * {@code PgDriver} is already registered.
     */
    public static synchronized void register() throws SQLException {
        if (registeredDriver != null) {
            throw new IllegalStateException("PgDriver is already registered");
        }
        PgDriver driver = new PgDriver();
        DriverManager.registerDriver(driver);
        registeredDriver = driver;
    }

    /**
     * Deregisters the {@code PgDriver} instance previously registered by {@link #register()} (pgjdbc
     * parity). Throws if no {@code PgDriver} is registered.
     */
    public static synchronized void deregister() throws SQLException {
        if (registeredDriver == null) {
            throw new IllegalStateException("PgDriver is not registered");
        }
        DriverManager.deregisterDriver(registeredDriver);
        registeredDriver = null;
    }

    /** Whether a {@code PgDriver} registered via {@link #register()} is currently registered. */
    public static boolean isRegistered() {
        return registeredDriver != null;
    }

    /** Whether auto-registration is enabled: the default unless {@code postgresql.client.jdbc.autoRegister=false}. */
    static boolean autoRegisterEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(AUTO_REGISTER_PROPERTY));
    }

    @Override
    public boolean acceptsURL(String url) {
        String prefix = matchingPrefix(url);
        if (prefix == null) {
            return false;
        }
        // The native jdbc:pg: scheme is always ours; the legacy scheme is arbitrated (ADR-0015).
        // acceptsURL has no Properties, so the policy comes from the URL query or the system property.
        return prefix.equals(NATIVE_PREFIX) || claimsLegacyScheme(resolveClaimScheme(url, null));
    }

    /**
     * The {@code claimPostgresqlScheme} policy in effect, resolved (highest first) from the URL query,
     * the connection {@link Properties}, the {@code postgresql.client.claimPostgresqlScheme} system property, then
     * the {@code auto} default (ADR-0015).
     */
    private static ClaimScheme resolveClaimScheme(String url, Properties info) {
        String value = queryParam(url, CLAIM_SCHEME_PROPERTY);
        if (value == null && info != null) {
            value = info.getProperty(CLAIM_SCHEME_PROPERTY);
        }
        if (value == null) {
            value = System.getProperty(CLAIM_SCHEME_SYSTEM_PROPERTY);
        }
        return ClaimScheme.from(value);
    }

    /**
     * Whether the native driver claims a legacy {@code jdbc:postgresql:} URL under the given policy.
     * Under {@code auto} it yields (returns {@code false}) when another {@code org.postgresql.Driver}
     * -- the real pgjdbc or the compat shim -- is registered with {@link DriverManager}, re-evaluated on
     * every call, and logs the yield once per JVM.
     */
    private static boolean claimsLegacyScheme(ClaimScheme policy) {
        String incumbent = registeredPostgresqlDriver();
        boolean claim = decideLegacyClaim(policy, incumbent != null);
        if (!claim && policy == ClaimScheme.AUTO && incumbent != null) {
            warnOnceOnYield(incumbent);
        }
        return claim;
    }

    /** The pure claim decision (a test seam): {@code auto} claims only when no incumbent is present. */
    static boolean decideLegacyClaim(ClaimScheme policy, boolean incumbentRegistered) {
        return switch (policy) {
            case ALWAYS -> true;
            case NEVER -> false;
            case AUTO -> !incumbentRegistered;
        };
    }

    /** The class name of a registered {@code org.postgresql.Driver}, or {@code null} if none is. */
    private static String registeredPostgresqlDriver() {
        Enumeration<Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements()) {
            String name = drivers.nextElement().getClass().getName();
            if (name.equals(POSTGRESQL_DRIVER_CLASS)) {
                return name;
            }
        }
        return null;
    }

    private static void warnOnceOnYield(String incumbent) {
        if (YIELD_WARNED.compareAndSet(false, true)) {
            LOG.warn(
                    "pg-java is yielding the jdbc:postgresql: scheme to {} (registered with DriverManager)."
                            + " Set claimPostgresqlScheme=always to claim it, or use the native jdbc:pg: scheme.",
                    incumbent);
        }
    }

    /** The {@code claimPostgresqlScheme} policy for the legacy scheme (ADR-0015). */
    enum ClaimScheme {
        /** Yield the legacy scheme to a registered {@code org.postgresql.Driver}, else claim it. */
        AUTO,
        /** Never claim the legacy scheme; only {@code jdbc:pg:} reaches the native driver. */
        NEVER,
        /** Always claim the legacy scheme, regardless of other registered drivers. */
        ALWAYS;

        /** Parses the policy; an absent or unrecognized value falls back to {@link #AUTO}. */
        static ClaimScheme from(String value) {
            if (value == null || value.isBlank()) {
                return AUTO;
            }
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "never" -> NEVER;
                case "always" -> ALWAYS;
                default -> AUTO;
            };
        }
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        return connect(url, info, null);
    }

    /**
     * Connects with an explicitly supplied {@link AuthenticationProvider}, which takes precedence
     * over any {@code authenticationPluginClassName} property. This is the programmatic entry point
     * the pgjdbc compatibility layer uses to inject a provider adapted from a pgjdbc
     * {@code AuthenticationPlugin}; pass {@code null} for the standard behaviour.
     */
    public Connection connect(String url, Properties info, AuthenticationProvider provider) throws SQLException {
        String prefix = matchingPrefix(url);
        if (prefix == null) {
            return null; // not our URL: let the next driver try (JDBC contract)
        }
        if (!prefix.equals(NATIVE_PREFIX) && !claimsLegacyScheme(resolveClaimScheme(url, info))) {
            return null; // legacy scheme yielded to another org.postgresql.Driver (ADR-0015)
        }
        Properties props = info == null ? new Properties() : info;
        PgConnectionConfig config = buildConfig(url, props);
        BatchArrayRewriter batchRewriter = resolveBatchRewriter(url, props);
        BatchValuesRewriter batchValuesRewriter = resolveMultiValuesRewriter(url, props);
        if (batchRewriter != null && batchValuesRewriter != null) {
            // Both rewrites requested: the array rewrite is strictly better and never hits the
            // parameter cap, so it wins and the multi-values rewriter is dropped (ADR-0016). Warn once.
            if (SUPERSEDE_WARNED.compareAndSet(false, true)) {
                LOG.warn(
                        "{0} and {1} are both enabled; the array rewrite takes precedence and the"
                                + " multi-values setting is ignored.",
                        REWRITE_BATCH_PROPERTY, REWRITE_BATCH_MULTIVALUES_PROPERTY);
            }
            batchValuesRewriter = null;
        }
        AuthenticationProvider effective =
                provider != null ? provider : loadAuthenticationProvider(props.getProperty(AUTH_PLUGIN_PROPERTY));
        try {
            org.postgresql.client.core.PgConnection core = effective == null
                    ? PgConnections.connect(config)
                    : PgConnections.connect(config, new StandardAuthenticator(effective), PgConnectionListener.NO_OP);
            return new PgConnection(core, config, batchRewriter, batchValuesRewriter);
        } catch (PgException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /**
     * Instantiates the named {@link AuthenticationProvider} via its public no-arg constructor, or
     * returns {@code null} when no class is configured. The provider supplies the connection's
     * secret at connect time (for example an AWS RDS IAM token).
     *
     * <p>The class is first resolved with {@code initialize=false} and its assignability to
     * {@link AuthenticationProvider} is checked <em>before</em> the class initializer or constructor
     * runs (N2.9), so a class name that does not implement the seam cannot execute code merely by
     * being named here.
     */
    private static AuthenticationProvider loadAuthenticationProvider(String className) throws SQLException {
        if (className == null || className.isBlank()) {
            return null;
        }
        String name = className.trim();
        try {
            Class<?> clazz = Class.forName(name, false, PgDriver.class.getClassLoader());
            if (!AuthenticationProvider.class.isAssignableFrom(clazz)) {
                throw new SQLException(AUTH_PLUGIN_PROPERTY + " class " + name + " does not implement "
                        + AuthenticationProvider.class.getName());
            }
            return (AuthenticationProvider) clazz.getDeclaredConstructor().newInstance();
        } catch (ClassNotFoundException e) {
            throw new SQLException("authentication plugin class not found: " + name, e);
        } catch (NoSuchMethodException e) {
            throw new SQLException("authentication plugin class " + name + " has no public no-arg constructor", e);
        } catch (ReflectiveOperationException e) {
            throw new SQLException("failed to instantiate authentication plugin class " + name, e);
        }
    }

    /**
     * Resolves the {@code rewriteBatchUsingArrays} property (ADR-0014) to a rewriter, or {@code null}
     * when disabled or unset. A URL-query value takes precedence over the {@link Properties} of the
     * same name (matching the rest of the driver's precedence), except that a custom class name is
     * accepted only from {@link Properties}; see {@link #rewriterSetting}.
     */
    private static BatchArrayRewriter resolveBatchRewriter(String url, Properties info) throws SQLException {
        String value = rewriterSetting(url, info, REWRITE_BATCH_PROPERTY, InsertArrayRewriter.ID);
        try {
            return BatchArrayRewriters.resolve(BatchRewriteSetting.fromProperty(value))
                    .orElse(null);
        } catch (RuntimeException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    /**
     * Resolves the {@code rewriteBatchUsingMultipleValues} property (ADR-0016) to a rewriter, or
     * {@code null} when disabled or unset. A URL-query value takes precedence over the {@link Properties}
     * of the same name (matching the rest of the driver's precedence), except that a custom class name
     * is accepted only from {@link Properties}; see {@link #rewriterSetting}.
     */
    private static BatchValuesRewriter resolveMultiValuesRewriter(String url, Properties info) throws SQLException {
        String value = rewriterSetting(url, info, REWRITE_BATCH_MULTIVALUES_PROPERTY, InsertMultiValuesRewriter.ID);
        try {
            return BatchValuesRewriters.resolve(BatchRewriteSetting.fromProperty(value))
                    .orElse(null);
        } catch (RuntimeException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    /**
     * The value of a rewriter property, from the URL query if present, else from {@link Properties}.
     * A custom rewriter class named in the URL is refused: a class name is code to run, and the URL is
     * the part of the configuration most often assembled from less trusted input, which is why
     * {@code authenticationPluginClassName} is read only from {@link Properties} too (N2.9). The
     * on/off spellings and the built-in id stay accepted from either.
     */
    private static String rewriterSetting(String url, Properties info, String property, String builtInId)
            throws SQLException {
        String fromUrl = queryParam(url, property);
        if (fromUrl == null) {
            return info.getProperty(property);
        }
        BatchRewriteSetting setting = BatchRewriteSetting.fromProperty(fromUrl);
        if (setting.mode() == BatchRewriteSetting.Mode.PINNED && !builtInId.equals(setting.selector())) {
            throw new SQLException(property + " in the connection URL names a custom rewriter class; a class"
                    + " name is accepted only from the connection Properties");
        }
        return fromUrl;
    }

    /** The raw value of the {@code name} query parameter in {@code url}, or {@code null} if absent. */
    private static String queryParam(String url, String name) {
        int q = url.indexOf('?');
        if (q < 0) {
            return null;
        }
        // Keys and values are compared decoded, and the last occurrence wins, exactly as the core
        // parser reads the same query: %72ewriteBatchUsingArrays= is the same key to it.
        String value = null;
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            if (eq >= 0 && decodeOrRaw(pair.substring(0, eq)).equals(name)) {
                value = decodeOrRaw(pair.substring(eq + 1));
            }
        }
        return value;
    }

    /**
     * Percent-decodes {@code s}, or returns it as is when an escape is malformed; the core parser
     * rejects such a URL when it builds the config.
     */
    private static String decodeOrRaw(String s) {
        try {
            return PercentDecoding.decode(s);
        } catch (PgException e) {
            return s;
        }
    }

    /** Builds a core config by merging the URL (higher precedence) with the supplied properties. */
    static PgConnectionConfig buildConfig(String url, Properties info) throws SQLException {
        StringBuilder uri = new StringBuilder(normalizeUri(url.substring("jdbc:".length())));
        char separator = uri.indexOf("?") >= 0 ? '&' : '?';
        // The properties go on the end of the query, where a repeated key's last value wins; skip
        // the ones the URL already sets, so the URL keeps its precedence.
        java.util.Set<String> urlKeys;
        try {
            urlKeys = queryKeys(uri.toString());
        } catch (PgException e) {
            throw PgSqlExceptions.wrap(e); // a malformed %-escape in a key
        }
        for (String name : info.stringPropertyNames()) {
            if (JDBC_ONLY_PROPERTIES.contains(name)) {
                continue; // JDBC-only: consumed by the driver, not a core connection-string key
            }
            String value = info.getProperty(name);
            if (value == null) {
                continue;
            }
            String key = PROPERTY_RENAMES.getOrDefault(name, name);
            if (urlKeys.contains(key)) {
                continue;
            }
            uri.append(separator).append(encode(key)).append('=').append(encode(value));
            separator = '&';
        }
        // JDBC-only names may also have arrived in the URL query; drop them so core never sees them.
        try {
            String stripped = uri.toString();
            for (String name : JDBC_ONLY_PROPERTIES) {
                stripped = stripQueryParam(stripped, name);
            }
            return ConnectionStringParser.parse(stripped);
        } catch (PgException e) {
            throw PgSqlExceptions.wrap(e);
        }
    }

    /** The decoded keys of {@code uri}'s query parameters. */
    private static java.util.Set<String> queryKeys(String uri) {
        java.util.Set<String> keys = new java.util.HashSet<>();
        int q = uri.indexOf('?');
        if (q < 0) {
            return keys;
        }
        for (String pair : uri.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            keys.add(PercentDecoding.decode(eq >= 0 ? pair.substring(0, eq) : pair));
        }
        return keys;
    }

    /** Returns {@code uri} with every {@code key=...} query parameter removed. */
    private static String stripQueryParam(String uri, String key) {
        int q = uri.indexOf('?');
        if (q < 0) {
            return uri;
        }
        StringBuilder kept = new StringBuilder();
        for (String pair : uri.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            String name = decodeOrRaw(eq >= 0 ? pair.substring(0, eq) : pair);
            if (name.equals(key)) {
                continue;
            }
            kept.append(kept.length() == 0 ? "" : "&").append(pair);
        }
        return kept.length() == 0 ? uri.substring(0, q) : uri.substring(0, q) + "?" + kept;
    }

    /**
     * Normalizes the JDBC subname (everything after {@code jdbc:}) into a connection string the core
     * parser understands. The full URI forms pass through unchanged; the host-less short forms
     * ({@code postgresql:dbname}) become {@code postgresql:///dbname} so core supplies the host.
     */
    private static String normalizeUri(String coreString) {
        String lower = coreString.toLowerCase(Locale.ROOT);
        if (lower.startsWith("postgresql://") || lower.startsWith("postgres://") || lower.startsWith("pg://")) {
            return coreString;
        }
        int colon = coreString.indexOf(':'); // the scheme colon: postgresql:... / postgres:... / pg:...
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
        props.add(property(
                AUTH_PLUGIN_PROPERTY,
                info,
                "Class name of an AuthenticationProvider that supplies the credential at connect time."));
        props.add(property("prepareThreshold", info, "Executions before a statement is server-prepared."));
        DriverPropertyInfo queryMode = property("preferQueryMode", info, "Query protocol preference.");
        queryMode.choices = new String[] {"simple", "extended", "extendedForPrepared", "extendedCacheEverything"};
        props.add(queryMode);
        props.add(property("defaultRowFetchSize", info, "Default fetch size for parameterized queries."));
        props.add(property(
                REWRITE_BATCH_PROPERTY,
                info,
                "Rewrite a batched INSERT into one array-parameterized statement (on/off, or a rewriter id/class)."));
        props.add(property(
                REWRITE_BATCH_MULTIVALUES_PROPERTY,
                info,
                "Rewrite a batched INSERT into a multi-row VALUES statement, pgjdbc-style "
                        + "(on/off, or a rewriter id/class)."));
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
        if (lower.startsWith(NATIVE_PREFIX)) {
            return NATIVE_PREFIX;
        }
        for (String prefix : LEGACY_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return prefix;
            }
        }
        return null;
    }

    /** Percent-encodes a value so it survives the core parser's {@code %XX}-only decoding. */
    static String encode(String value) {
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
