package org.postgresql.client.core.internal.jdbc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Autosave;
import org.postgresql.client.core.ChannelBindingMode;
import org.postgresql.client.core.EscapeSyntaxCallMode;
import org.postgresql.client.core.HostAndPort;
import org.postgresql.client.core.PgConfigurationException;
import org.postgresql.client.core.PgConnectionConfig;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.ProtocolVersionPolicy;
import org.postgresql.client.core.QueryMode;
import org.postgresql.client.core.RequireAuth;
import org.postgresql.client.core.Secret;
import org.postgresql.client.core.SslConfig;
import org.postgresql.client.core.SslMode;
import org.postgresql.client.core.SslNegotiation;
import org.postgresql.client.core.StringType;
import org.postgresql.client.core.TargetServerType;
import org.postgresql.client.core.internal.PgPassFile;

/**
 * Parses connection strings into a {@link PgConnectionConfig} (ADR-0004).
 *
 * <p>Accepts the {@code postgresql://} (and {@code postgres://}) URI form, the native
 * {@code pg://} scheme (ADR-0015; identical grammar after the scheme), and the libpq
 * key-value form ({@code host=... user=...}). Supports comma-separated multi-host lists
 * with per-host ports, bracketed IPv6 literals, percent-decoding of URI components, and
 * {@code PG*} environment variables as defaults. Precedence: values in the connection
 * string override environment variables override built-in defaults.
 *
 * <p>Multi-host strings are supported end to end: the parsed hosts are tried in order
 * (optionally shuffled when {@code loadBalanceHosts} is set) with failover, filtered by
 * {@code targetServerType}. See {@link PgConnections#connect}.
 */
public final class ConnectionStringParser {

    private static final Set<String> URI_SCHEMES = Set.of("postgresql://", "postgres://", "pg://");

    private ConnectionStringParser() {}

    public static PgConnectionConfig parse(String connectionString) {
        return parse(connectionString, System.getenv());
    }

    public static PgConnectionConfig parse(String connectionString, Map<String, String> env) {
        if (connectionString == null) {
            throw new PgConfigurationException("connection string is null");
        }
        Map<String, String> params = new LinkedHashMap<>();
        List<HostAndPort> hosts = new ArrayList<>();

        String scheme = matchingScheme(connectionString);
        if (scheme != null) {
            parseUri(connectionString.substring(scheme.length()), params, hosts);
        } else {
            parseKeyValue(connectionString, params);
        }
        return toConfig(params, hosts, env == null ? Map.of() : env);
    }

    private static @Nullable String matchingScheme(String s) {
        for (String scheme : URI_SCHEMES) {
            if (s.regionMatches(true, 0, scheme, 0, scheme.length())) {
                return s.substring(0, scheme.length());
            }
        }
        return null;
    }

    // -- URI form: [user[:password]@][hostlist][/dbname][?params] --

    private static void parseUri(String rest, Map<String, String> params, List<HostAndPort> hosts) {
        String query = null;
        int q = rest.indexOf('?');
        if (q >= 0) {
            query = rest.substring(q + 1);
            rest = rest.substring(0, q);
        }

        String authority = rest;
        String path = "";
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            authority = rest.substring(0, slash);
            path = rest.substring(slash + 1);
        }

        int at = authority.indexOf('@');
        if (at >= 0) {
            String userinfo = authority.substring(0, at);
            authority = authority.substring(at + 1);
            int colon = userinfo.indexOf(':');
            if (colon >= 0) {
                putIfAbsent(params, "user", decode(userinfo.substring(0, colon)));
                putIfAbsent(params, "password", decode(userinfo.substring(colon + 1)));
            } else if (!userinfo.isEmpty()) {
                putIfAbsent(params, "user", decode(userinfo));
            }
        }

        if (!authority.isEmpty()) {
            for (String host : authority.split(",", -1)) {
                // Percent-decode the host component; brackets/colons pass through decode untouched,
                // and percent-encoded IPv6 zone ids etc. are tolerated.
                hosts.add(parseHost(decode(host)));
            }
        }

        if (!path.isEmpty()) {
            putIfAbsent(params, "dbname", decode(path));
        }

        if (query != null && !query.isEmpty()) {
            // A key repeated in the query keeps its last value, as libpq, pgjdbc and the compat
            // driver read it; the userinfo and path above still take precedence over the query.
            Map<String, String> queryParams = new LinkedHashMap<>();
            for (String pair : query.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String key = eq < 0 ? pair : pair.substring(0, eq);
                String value = eq < 0 ? "" : pair.substring(eq + 1);
                queryParams.put(decode(key), decode(value));
            }
            queryParams.forEach((key, value) -> putIfAbsent(params, key, value));
        }
    }

    private static HostAndPort parseHost(String hostPort) {
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close < 0) {
                throw new PgConfigurationException("unterminated IPv6 host: " + hostPort);
            }
            String host = hostPort.substring(1, close);
            String afterBracket = hostPort.substring(close + 1);
            int port = afterBracket.startsWith(":") ? parsePort(afterBracket.substring(1)) : HostAndPort.DEFAULT_PORT;
            return new HostAndPort(host, port);
        }
        long colons = hostPort.chars().filter(c -> c == ':').count();
        if (colons == 1) {
            int colon = hostPort.indexOf(':');
            String portText = hostPort.substring(colon + 1);
            int port = portText.isEmpty() ? HostAndPort.DEFAULT_PORT : parsePort(portText);
            return new HostAndPort(hostPort.substring(0, colon), port);
        }
        // 0 colons (host) or >=2 colons (unbracketed IPv6): the whole string is the host.
        return HostAndPort.of(hostPort);
    }

    private static int parsePort(String portText) {
        try {
            return Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new PgConfigurationException("invalid port: " + portText, e);
        }
    }

    // -- libpq key-value form: host=localhost port=5432 dbname=test ... --

    private static void parseKeyValue(String input, Map<String, String> params) {
        int i = 0;
        int n = input.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(input.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int eq = input.indexOf('=', i);
            if (eq < 0) {
                throw new PgConfigurationException("malformed key-value connection string near: " + input.substring(i));
            }
            String key = input.substring(i, eq).trim();
            i = eq + 1;
            StringBuilder value = new StringBuilder();
            if (i < n && input.charAt(i) == '\'') {
                i++;
                boolean closed = false;
                while (i < n) {
                    char c = input.charAt(i);
                    if (c == '\'') {
                        closed = true;
                        i++; // consume the closing quote
                        break;
                    }
                    if (c == '\\' && i + 1 < n) {
                        i++;
                        c = input.charAt(i);
                    }
                    value.append(c);
                    i++;
                }
                if (!closed) {
                    throw new PgConfigurationException(
                            "malformed key-value connection string: unterminated quoted value for key '" + key + "'");
                }
            } else {
                while (i < n && !Character.isWhitespace(input.charAt(i))) {
                    value.append(input.charAt(i));
                    i++;
                }
            }
            params.put(key, value.toString()); // a repeated key keeps its last value, as in libpq
        }
    }

    // -- Build the config, applying environment-variable defaults and precedence. --

    private static PgConnectionConfig toConfig(
            Map<String, String> params, List<HostAndPort> hosts, Map<String, String> environment) {
        // ignoreEnvironment=true drops the whole PG* environment in one step, rather than naming the
        // variables to distrust: the set grows, and a list that has to be maintained is a list that
        // will be out of date. Everything below reads the environment only through this map, so
        // emptying it here is the entire mechanism. Deliberately a connection parameter and nothing
        // else -- an environment variable that switched off the environment would be circular, and
        // the callers who need this are exactly the ones that do not control the environment.
        Map<String, String> env = ignoreEnvironment(params) ? Map.of() : environment;
        PgConnectionConfig.Builder builder = PgConnectionConfig.builder();

        // hostaddr/host param can supply hosts when the authority did not.
        if (hosts.isEmpty()) {
            String hostParam = firstNonNull(params.get("host"), params.get("hostaddr"), env.get("PGHOST"));
            String portParam = firstNonNull(params.get("port"), env.get("PGPORT"));
            int defaultPort = portParam == null ? HostAndPort.DEFAULT_PORT : parsePort(portParam);
            if (hostParam != null) {
                for (String h : hostParam.split(",", -1)) {
                    hosts.add(new HostAndPort(h, defaultPort));
                }
            } else {
                hosts.add(new HostAndPort("localhost", defaultPort));
            }
        }
        hosts.forEach(builder::host);

        String user = firstNonNull(params.get("user"), env.get("PGUSER"));
        if (user != null) {
            builder.user(user);
        }
        String database = firstNonNull(params.get("dbname"), params.get("database"), env.get("PGDATABASE"));
        if (database != null) {
            builder.database(database);
        }
        String password = firstNonNull(params.get("password"), env.get("PGPASSWORD"));
        if (password != null) {
            builder.password(password);
        } else {
            passFileSecret(params, env, hosts, user, database).ifPresent(builder::password);
        }
        String appName = firstNonNull(params.get("application_name"), params.get("appname"), env.get("PGAPPNAME"));
        if (appName != null) {
            builder.applicationName(appName);
        }
        String urlSslMode = params.get("sslmode");
        String sslmode = firstNonNull(urlSslMode, env.get("PGSSLMODE"));
        if (sslmode != null) {
            builder.sslMode(SslMode.fromString(sslmode));
        }
        // ssl=true means validate the certificate AND the hostname (ADR-0009), i.e.
        // verify-full, unless an sslmode PARAMETER already chose the policy. PGSSLMODE from the
        // environment does not defer it: a URL parameter outranks the environment, so a stray
        // PGSSLMODE=disable must not silently turn an explicit ssl=true into a cleartext session.
        String ssl = params.get("ssl");
        if (ssl != null && urlSslMode == null) {
            if (isTruthy(ssl)) {
                builder.sslMode(SslMode.VERIFY_FULL);
            } else if (!isFalsy(ssl)) {
                // ssl=require or ssl=verify-full must not quietly leave the connection at prefer.
                throw new PgConfigurationException("invalid ssl: " + ssl + " (expected true or false)");
            }
        }
        String channelBinding = firstNonNull(params.get("channel_binding"), env.get("PGCHANNELBINDING"));
        if (channelBinding != null) {
            builder.channelBinding(ChannelBindingMode.fromString(channelBinding));
        }
        String requireAuth = firstNonNull(params.get("require_auth"), env.get("PGREQUIREAUTH"));
        if (requireAuth != null) {
            builder.requireAuth(RequireAuth.fromString(requireAuth));
        }
        String stringType = params.get("stringtype");
        if (stringType != null) {
            builder.stringType(StringType.fromString(stringType));
        }
        String callMode = params.get("escapeSyntaxCallMode");
        if (callMode != null) {
            builder.escapeSyntaxCallMode(EscapeSyntaxCallMode.fromString(callMode));
        }
        String queryMode = params.get("preferQueryMode");
        if (queryMode != null) {
            builder.queryMode(QueryMode.fromString(queryMode));
        }
        String fetchSize = params.get("defaultRowFetchSize");
        if (fetchSize != null) {
            builder.defaultFetchSize(parseFetchSize(fetchSize));
        }
        String prepareThreshold = params.get("prepareThreshold");
        if (prepareThreshold != null) {
            builder.prepareThreshold(parseNonNegativeInt("prepareThreshold", prepareThreshold));
        }
        String cacheQueries = params.get("preparedStatementCacheQueries");
        if (cacheQueries != null) {
            builder.preparedStatementCacheQueries(parseNonNegativeInt("preparedStatementCacheQueries", cacheQueries));
        }
        String autosave = params.get("autosave");
        if (autosave != null) {
            builder.autosave(Autosave.fromString(autosave));
        }
        String targetServerType = firstNonNull(params.get("targetServerType"), env.get("PGTARGETSESSIONATTRS"));
        if (targetServerType != null) {
            builder.targetServerType(TargetServerType.fromString(targetServerType));
        }
        String allowUnencrypted = params.get("allowUnencryptedPasswordAuth");
        if (allowUnencrypted != null) {
            builder.allowUnencryptedPasswordAuth(isTruthy(allowUnencrypted));
        }
        String loadBalance = params.get("loadBalanceHosts");
        if (loadBalance != null) {
            builder.loadBalanceHosts(isTruthy(loadBalance));
        }
        builder.sslConfig(buildSslConfig(params, env));
        String sslNegotiation = firstNonNull(params.get("sslnegotiation"), env.get("PGSSLNEGOTIATION"));
        if (sslNegotiation != null) {
            builder.sslNegotiation(SslNegotiation.fromString(sslNegotiation));
        }
        String protocolVersion = params.get("protocolVersion");
        if (protocolVersion != null) {
            builder.protocolVersionPolicy(ProtocolVersionPolicy.fromString(protocolVersion));
        }
        String connectTimeout = firstNonNull(params.get("connect_timeout"), env.get("PGCONNECT_TIMEOUT"));
        if (connectTimeout != null) {
            builder.connectTimeout(parseSecondsTimeout("connect_timeout", connectTimeout));
        }
        String loginTimeout = params.get("loginTimeout");
        if (loginTimeout != null) {
            builder.loginTimeout(parseSecondsTimeout("loginTimeout", loginTimeout));
        }
        String socketTimeout = params.get("socketTimeout");
        if (socketTimeout != null) {
            builder.socketTimeout(parseSecondsTimeout("socketTimeout", socketTimeout));
        }
        String cancelSignalTimeout = params.get("cancelSignalTimeout");
        if (cancelSignalTimeout != null) {
            builder.cancelTimeout(parseSecondsTimeout("cancelSignalTimeout", cancelSignalTimeout));
        }
        String socketFactory = params.get("socketFactory");
        if (socketFactory != null) {
            builder.socketFactory(socketFactory);
        }
        String socketFactoryArg = params.get("socketFactoryArg");
        if (socketFactoryArg != null) {
            builder.socketFactoryArg(socketFactoryArg);
        }
        String options = firstNonNull(params.get("options"), env.get("PGOPTIONS"));
        if (options != null) {
            builder.options(options);
        }

        // Any unrecognized key is treated as a server runtime parameter.
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!RECOGNIZED_KEYS.contains(entry.getKey())) {
                builder.runtimeParameter(entry.getKey(), entry.getValue());
            }
        }
        return builder.build();
    }

    /** Whether this connection string opts out of the {@code PG*} environment entirely. */
    private static boolean ignoreEnvironment(Map<String, String> params) {
        String value = params.get("ignoreEnvironment");
        return value != null && isTruthy(value);
    }

    /**
     * The password from a pgpass file, when the caller asked for one. Reading a file in the user's
     * home directory is not something a library should do uninvited, so this is off unless
     * {@code passfile=<path>} names one or {@code usepassfile=true} opts into the standard location
     * ({@code PGPASSFILE}, else {@code ~/.pgpass}). {@code PGPASSFILE} alone only *locates* the file;
     * it does not enable reading, or the environment could turn the behavior on by itself.
     *
     * <p>Only consulted when no password is configured, and only for the first host: a multi-host
     * URL that needs different passwords per host wants a wildcard pgpass entry, which is how libpq
     * users write them anyway.
     */
    private static Optional<Secret> passFileSecret(
            Map<String, String> params,
            Map<String, String> env,
            List<HostAndPort> hosts,
            @Nullable String user,
            @Nullable String database) {
        String configured = params.get("passfile");
        String useDefaultValue = params.get("usepassfile");
        boolean useDefault = useDefaultValue != null && isTruthy(useDefaultValue);
        if (configured == null && !useDefault) {
            return Optional.empty();
        }
        if (user == null) {
            return Optional.empty(); // a pgpass entry is keyed by user; without one there is nothing to match
        }
        Path file = configured != null ? Path.of(configured) : PgPassFile.defaultPath(env);
        requirePrivatePermissions(file);
        HostAndPort host = hosts.isEmpty() ? new HostAndPort("localhost", HostAndPort.DEFAULT_PORT) : hosts.get(0);
        return PgPassFile.lookupFile(file, host.host(), host.port(), database != null ? database : user, user);
    }

    /**
     * Refuses a pgpass file that is readable by anyone but its owner, as libpq does. A password file
     * the whole machine can read is not a password file.
     */
    private static void requirePrivatePermissions(Path file) {
        if (!Files.exists(file)) {
            return; // absent is not an error; lookupFile treats it as "no entry"
        }
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
            if (permissions.stream().anyMatch(GROUP_OR_WORLD)) {
                throw new PgConfigurationException("pgpass file " + file + " is readable by group or others;"
                        + " refusing to read a password from it (chmod 0600 it, as libpq requires)");
            }
        } catch (UnsupportedOperationException | IOException e) {
            // Not a POSIX filesystem (Windows): no permission model to check against.
        }
    }

    private static final java.util.function.Predicate<PosixFilePermission> GROUP_OR_WORLD = permission ->
            permission.name().startsWith("GROUP") || permission.name().startsWith("OTHERS");

    private static final Set<String> RECOGNIZED_KEYS = Set.of(
            "allowUnencryptedPasswordAuth",
            "ignoreEnvironment",
            "passfile",
            "usepassfile",
            "host",
            "hostaddr",
            "port",
            "user",
            "password",
            "dbname",
            "database",
            "application_name",
            "appname",
            "sslmode",
            "ssl",
            "sslrootcert",
            "sslcert",
            "sslkey",
            "sslpassword",
            "sslcrl",
            "sslsni",
            "sslnegotiation",
            "ssl_min_protocol_version",
            "ssl_max_protocol_version",
            "channel_binding",
            "require_auth",
            "stringtype",
            "escapeSyntaxCallMode",
            "preferQueryMode",
            "defaultRowFetchSize",
            "prepareThreshold",
            "preparedStatementCacheQueries",
            "autosave",
            "targetServerType",
            "loadBalanceHosts",
            "protocolVersion",
            "connect_timeout",
            "loginTimeout",
            "socketTimeout",
            "cancelSignalTimeout",
            "socketFactory",
            "socketFactoryArg",
            "options");

    /** Builds the TLS trust material from {@code ssl*} keys and {@code PGSSL*} env vars. */
    private static SslConfig buildSslConfig(Map<String, String> params, Map<String, String> env) {
        SslConfig.Builder ssl = SslConfig.builder();
        String rootCert = firstNonNull(params.get("sslrootcert"), env.get("PGSSLROOTCERT"));
        if (rootCert != null) {
            ssl.rootCertFile(Path.of(rootCert));
        }
        String cert = firstNonNull(params.get("sslcert"), env.get("PGSSLCERT"));
        if (cert != null) {
            ssl.certFile(Path.of(cert));
        }
        String key = firstNonNull(params.get("sslkey"), env.get("PGSSLKEY"));
        if (key != null) {
            ssl.keyFile(Path.of(key));
        }
        String keyPassword = params.get("sslpassword");
        if (keyPassword != null) {
            ssl.keyPassword(Secret.copyOf(keyPassword));
        }
        String crl = firstNonNull(params.get("sslcrl"), env.get("PGSSLCRL"));
        if (crl != null) {
            ssl.crlFile(Path.of(crl));
        }
        String sni = firstNonNull(params.get("sslsni"), env.get("PGSSLSNI"));
        if (sni != null) {
            ssl.sni(isTruthy(sni));
        }
        String minVersion = params.get("ssl_min_protocol_version");
        if (minVersion != null) {
            ssl.minProtocolVersion(minVersion);
        }
        String maxVersion = params.get("ssl_max_protocol_version");
        if (maxVersion != null) {
            ssl.maxProtocolVersion(maxVersion);
        }
        return ssl.build();
    }

    private static Duration parseSecondsTimeout(String name, String seconds) {
        try {
            // pgjdbc accepts fractional seconds for its timeout properties (for example
            // loginTimeout=10.0), so decimals are parsed and rounded to milliseconds.
            String trimmed = seconds.trim();
            Duration value;
            if (trimmed.indexOf('.') < 0) {
                value = Duration.ofSeconds(Long.parseLong(trimmed));
            } else {
                double parsed = Double.parseDouble(trimmed);
                if (!Double.isFinite(parsed)) {
                    throw new PgConfigurationException("invalid " + name + ": " + seconds);
                }
                value = Duration.ofMillis(Math.round(parsed * 1000d));
            }
            if (value.isNegative()) {
                throw new PgConfigurationException(name + " must be >= 0: " + seconds);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new PgConfigurationException("invalid " + name + ": " + seconds, e);
        }
    }

    private static void putIfAbsent(Map<String, String> params, String key, String value) {
        params.putIfAbsent(key, value);
    }

    private static int parseNonNegativeInt(String name, String value) {
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 0) {
                throw new PgConfigurationException(name + " must be >= 0: " + value);
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new PgConfigurationException("invalid " + name + ": " + value, e);
        }
    }

    private static int parseFetchSize(String value) {
        try {
            int fetchSize = Integer.parseInt(value.trim());
            if (fetchSize < 0) {
                throw new PgConfigurationException("defaultRowFetchSize must be >= 0: " + value);
            }
            return fetchSize;
        } catch (NumberFormatException e) {
            throw new PgConfigurationException("invalid defaultRowFetchSize: " + value, e);
        }
    }

    /** A boolean-ish property value; an empty value (bare {@code ssl}) counts as true. */
    private static boolean isTruthy(String value) {
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        return v.isEmpty() || v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("on");
    }

    private static boolean isFalsy(String value) {
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        return v.equals("false") || v.equals("0") || v.equals("no") || v.equals("off");
    }

    private static @Nullable String firstNonNull(@Nullable String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String decode(String s) {
        return PercentDecoding.decode(s);
    }
}
