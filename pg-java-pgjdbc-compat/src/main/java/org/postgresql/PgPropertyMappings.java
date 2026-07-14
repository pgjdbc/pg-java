package org.postgresql;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The single source of truth mapping pgjdbc connection-property names onto the spellings the
 * pg-java JDBC driver and core understand. Both {@link Driver}'s property/URL translation and the
 * {@link PGProperty} catalog read from this table, so the two cannot drift.
 *
 * <p>Each entry classifies a pgjdbc property as:
 *
 * <ul>
 *   <li>{@link Support#MAPPED} -- forwarded to core under {@code coreName}, with an optional value
 *       translator for enum spellings that differ (for example pgjdbc {@code extendedForPrepared}
 *       vs core {@code extended-for-prepared}).
 *   <li>{@link Support#EMULATED} -- not a simple rename; {@link Driver} synthesizes the behavior
 *       (for example {@code currentSchema} folds into {@code options=-c search_path=...} and
 *       {@code readOnly} is applied to the connection after connect). Emulated properties are not
 *       forwarded verbatim.
 *   <li>{@link Support#UNSUPPORTED} -- recognized as a real pgjdbc property but not yet honored by
 *       pg-java; dropped with a one-time warning rather than forwarded as a bogus server runtime
 *       parameter.
 * </ul>
 *
 * <p>Names not present in this table at all are treated as unknown: dropped with a warning.
 */
final class PgPropertyMappings {

    enum Support {
        MAPPED,
        EMULATED,
        UNSUPPORTED
    }

    /** A single pgjdbc property and how pg-java handles it. */
    static final class Mapping {
        final String pgName;
        final String coreName; // non-null only for MAPPED
        final UnaryOperator<String> valueMapper; // null = identity
        final Support support;
        final String defaultValue; // may be null
        final String description;

        private Mapping(
                String pgName,
                String coreName,
                UnaryOperator<String> valueMapper,
                Support support,
                String defaultValue,
                String description) {
            this.pgName = pgName;
            this.coreName = coreName;
            this.valueMapper = valueMapper;
            this.support = support;
            this.defaultValue = defaultValue;
            this.description = description;
        }

        /** Applies the value translator (if any) to a property value. */
        String mapValue(String value) {
            if (value == null || valueMapper == null) {
                return value;
            }
            return valueMapper.apply(value);
        }
    }

    private static final Map<String, Mapping> BY_NAME = new LinkedHashMap<>();

    private static void mapped(String pgName, String coreName, String defaultValue, String description) {
        mapped(pgName, coreName, null, defaultValue, description);
    }

    private static void mapped(
            String pgName,
            String coreName,
            UnaryOperator<String> valueMapper,
            String defaultValue,
            String description) {
        BY_NAME.put(pgName, new Mapping(pgName, coreName, valueMapper, Support.MAPPED, defaultValue, description));
    }

    private static void emulated(String pgName, String defaultValue, String description) {
        BY_NAME.put(pgName, new Mapping(pgName, null, null, Support.EMULATED, defaultValue, description));
    }

    private static void unsupported(String pgName, String description) {
        BY_NAME.put(pgName, new Mapping(pgName, null, null, Support.UNSUPPORTED, null, description));
    }

    // -- Value translators for properties whose pgjdbc spelling differs from core's. --

    private static String mapPreferQueryMode(String v) {
        switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "extendedforprepared":
                return "extended-for-prepared";
            case "extendedcacheeverything":
                // Closest core equivalent: extended protocol with caching enabled. Documented
                // approximation; core has no separate "cache everything" knob.
                return "extended";
            default:
                return v;
        }
    }

    private static String mapAutosave(String v) {
        // pgjdbc adds "conservative"; core has only never/always. Treat conservative as always
        // (a documented approximation: savepoint around every statement).
        return "conservative".equalsIgnoreCase(v.trim()) ? "always" : v;
    }

    private static String mapPrepareThreshold(String v) {
        // Core is strict (a threshold is a count), so pgjdbc's negative sentinel is translated
        // here; the sentinel's force-binary aspect has no analogue (codecs already pick binary
        // per type).
        try {
            int requested = Integer.parseInt(v.trim());
            int normalized = VendorSettings.normalizePrepareThreshold(requested);
            return normalized == requested ? v : Integer.toString(normalized);
        } catch (NumberFormatException e) {
            return v; // let core report the malformed value
        }
    }

    private static String mapProtocolVersion(String v) {
        // pgjdbc uses the bare major "3"; core uses 3.0 / 3.2 / latest.
        return "3".equals(v.trim()) ? "3.0" : v;
    }

    private static String mapReWriteBatchedInserts(String v) {
        // pgjdbc reWriteBatchedInserts is a boolean; pg-java's rewriteBatchUsingMultipleValues takes on/off.
        if (v == null) {
            return "off";
        }
        switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "true":
            case "on":
            case "yes":
            case "1":
                return "on";
            default:
                return "off";
        }
    }

    static {
        // -- Core identity / connection --
        mapped("user", "user", null, "The database user to connect as.");
        mapped("password", "password", null, "The user's password.");
        mapped("PGDBNAME", "dbname", null, "The database name.");
        mapped("PGHOST", "host", null, "The server host name(s).");
        mapped("PGPORT", "port", null, "The server port number(s).");
        mapped("options", "options", null, "Server command-line options sent at connect.");
        mapped("ApplicationName", "application_name", null, "The reported application_name.");
        mapped("applicationName", "application_name", null, "The reported application_name.");

        // -- TLS --
        mapped("ssl", "ssl", null, "Whether to require a validated TLS connection.");
        mapped("sslmode", "sslmode", null, "TLS policy: disable, allow, prefer, require, verify-ca, verify-full.");
        mapped("sslrootcert", "sslrootcert", null, "Path to the CA certificate.");
        mapped("sslcert", "sslcert", null, "Path to the client certificate.");
        mapped("sslkey", "sslkey", null, "Path to the client private key.");
        mapped("sslpassword", "sslpassword", null, "Passphrase for an encrypted client key.");
        mapped("sslnegotiation", "sslnegotiation", null, "TLS initiation: postgres or direct.");
        mapped("channelBinding", "channel_binding", null, "SCRAM channel binding: disable, prefer, require.");

        // -- Timeouts (all in seconds, pgjdbc semantics) --
        mapped("connectTimeout", "connect_timeout", null, "Connection establishment timeout, in seconds.");
        mapped("loginTimeout", "loginTimeout", null, "Authentication phase timeout, in seconds.");
        mapped("socketTimeout", "socketTimeout", null, "Socket read timeout, in seconds.");
        mapped("cancelSignalTimeout", "cancelSignalTimeout", null, "Query-cancel signal timeout, in seconds.");

        // -- Query mode, prepared statements, fetch --
        mapped(
                "preferQueryMode",
                "preferQueryMode",
                PgPropertyMappings::mapPreferQueryMode,
                "extended",
                "Query protocol preference: simple, extended, extendedForPrepared.");
        mapped(
                "prepareThreshold",
                "prepareThreshold",
                PgPropertyMappings::mapPrepareThreshold,
                Integer.toString(VendorSettings.DEFAULT_PREPARE_THRESHOLD),
                "Executions before a statement is server-prepared (pgjdbc's -1 sentinel maps to 1).");
        mapped(
                "preparedStatementCacheQueries",
                "preparedStatementCacheQueries",
                "256",
                "Max server-prepared statements cached per connection (0 disables).");
        mapped("defaultRowFetchSize", "defaultRowFetchSize", "0", "Default fetch size for parameterized queries.");
        mapped(
                "autosave",
                "autosave",
                PgPropertyMappings::mapAutosave,
                "never",
                "Savepoint mode in transactions: never, always, conservative.");
        mapped("stringtype", "stringtype", "varchar", "String parameter typing: varchar or unspecified.");
        mapped(
                "protocolVersion",
                "protocolVersion",
                PgPropertyMappings::mapProtocolVersion,
                null,
                "Requested protocol version (pgjdbc: 3).");

        // pgjdbc's socketFactory/socketFactoryArg semantics (class name, optional String ctor
        // argument, used for the main and cancel sockets) are implemented by core under the same
        // names, so the values pass through unchanged.
        mapped("socketFactory", "socketFactory", null, "Class name of a javax.net.SocketFactory.");
        mapped("socketFactoryArg", "socketFactoryArg", null, "Argument for the SocketFactory constructor.");

        // -- Multi-host --
        mapped("targetServerType", "targetServerType", "any", "Server selection: any, primary, secondary, ...");
        mapped("loadBalanceHosts", "loadBalanceHosts", "false", "Randomize the host connection order.");

        // -- Emulated (synthesized by the Driver, not forwarded verbatim) --
        emulated("currentSchema", null, "Schema search path; folded into options as -c search_path=...");
        emulated("readOnly", "false", "Put the connection into read-only mode after connect.");

        // -- Recognized but not yet supported (warn + drop) --
        unsupported("readOnlyMode", "Read-only enforcement mode (transaction/always/ignore).");
        unsupported("tcpKeepAlive", "Enable TCP keepalive on the socket.");
        unsupported("tcpNoDelay", "Disable Nagle's algorithm on the socket.");
        // pgjdbc rewrites a batched INSERT into one multi-row VALUES statement; pg-java's faithful
        // analogue is the multi-values rewrite (ADR-0016), a JDBC-layer knob the native driver reads and
        // strips before core. Map the pgjdbc boolean onto rewriteBatchUsingMultipleValues=on/off so a
        // drop-in app that sets reWriteBatchedInserts=true gets pgjdbc's actual batch path (same SQL
        // shape and plan-cache profile). pg-java's superior array rewrite is opt-in via the native
        // rewriteBatchUsingArrays property, which passes through under its own name below.
        mapped(
                "reWriteBatchedInserts",
                "rewriteBatchUsingMultipleValues",
                PgPropertyMappings::mapReWriteBatchedInserts,
                "false",
                "Rewrite batched INSERTs into one multi-row VALUES statement "
                        + "(pg-java rewriteBatchUsingMultipleValues).");
        // The native array rewrite (ADR-0014) stays opt-in through the compat driver under its native
        // name and value spellings (off/on/v1): the pair passes through untouched and the native JDBC
        // layer reads and strips it exactly as it does when loaded directly.
        mapped(
                "rewriteBatchUsingArrays",
                "rewriteBatchUsingArrays",
                null,
                "Rewrite batched INSERTs into one array-parameter statement "
                        + "(pg-java native rewriteBatchUsingArrays, passed through).");
        unsupported("binaryTransfer", "Use binary wire format for transfers.");
        unsupported("binaryTransferEnable", "OIDs to force binary transfer for.");
        unsupported("binaryTransferDisable", "OIDs to force text transfer for.");
        unsupported("sendBufferSize", "Socket send buffer size.");
        unsupported("receiveBufferSize", "Socket receive buffer size.");
        unsupported("maxResultBuffer", "Maximum buffered result size.");
        unsupported("unknownLength", "Assumed display size for unknown-length types.");
        unsupported("disableColumnSanitiser", "Skip lower-casing of result-set column labels.");
        unsupported("hideUnprivilegedObjects", "Hide objects the user cannot access in metadata.");
        unsupported("preparedStatementCacheSizeMiB", "Prepared-statement cache memory budget, in MiB.");
        unsupported("databaseMetadataCacheFields", "Metadata field cache size (count).");
        unsupported("databaseMetadataCacheFieldsMiB", "Metadata field cache memory budget, in MiB.");
        unsupported("adaptiveFetch", "Adaptively size fetches from row width.");
        unsupported("adaptiveFetchMinimum", "Minimum adaptive fetch size.");
        unsupported("adaptiveFetchMaximum", "Maximum adaptive fetch size.");
        unsupported("cleanupSavepoints", "Release autosave savepoints eagerly.");
        unsupported("logServerErrorDetail", "Include server error detail in logs/messages.");
        unsupported("loggerLevel", "pgjdbc java.util.logging level; pg-java logs via SLF4J.");
        unsupported("loggerFile", "pgjdbc java.util.logging file; pg-java logs via SLF4J.");
        unsupported("logUnclosedConnections", "Log stack traces of unclosed connections.");
        unsupported("assumeMinServerVersion", "Assume a minimum server version to skip a round trip.");
        unsupported("escapeSyntaxCallMode", "How {call} is translated for CallableStatement.");
        unsupported("sslfactory", "Custom SSLSocketFactory class name.");
        unsupported("sslfactoryarg", "Argument passed to the custom SSLSocketFactory.");
        unsupported("sslhostnameverifier", "Custom HostnameVerifier class name.");
        unsupported("sslpasswordcallback", "Custom callback supplying the SSL key passphrase.");
        unsupported("xmlFactoryFactory", "Custom XML factory for SQLXML.");
        unsupported("replication", "Open the connection in replication mode.");
        unsupported("localSocketAddress", "Bind the client socket to a local address.");
        unsupported("hostRecheckSeconds", "How long to cache multi-host status.");
        unsupported("groupStartupParameters", "Group startup parameters in the startup message.");

        unsupported("sslResponseTimeout", "Timeout awaiting the server's SSLRequest response.");
        unsupported("quoteReturningIdentifiers", "Quote identifiers in generated-key RETURNING clauses.");
        // Handled in the compat Driver: the class is instantiated and adapted to the core
        // credential seam, so it is consumed here rather than forwarded to core.
        emulated(
                "authenticationPluginClassName",
                null,
                "Class name of an AuthenticationPlugin (or native AuthenticationProvider) supplying the credential.");

        // pgjdbc requireAuth and the native require_auth share libpq's method-list semantics
        // (comma-separated names, '!' to reject), so the value passes through unchanged.
        mapped("requireAuth", "require_auth", null, "Acceptable authentication methods (libpq require_auth).");
        unsupported("classLoaderStrategy", "Classloader search order for property-named classes.");

        // -- GSS / Kerberos / SSPI: out of scope (ADR-0004). --
        unsupported("gssEncMode", "GSSAPI transport encryption mode (GSS is out of scope).");
        unsupported("sspiServiceClass", "SSPI service class (SSPI is out of scope).");
        unsupported("gsslib", "GSSAPI library selection (GSS is out of scope).");
        unsupported("jaasApplicationName", "JAAS application name (GSS is out of scope).");
        unsupported("jaasLogin", "Whether to perform a JAAS login (GSS is out of scope).");
        unsupported("kerberosServerName", "Kerberos service principal (GSS is out of scope).");
        unsupported("useSpnego", "Use SPNEGO for GSS (GSS is out of scope).");
        unsupported("gssResponseTimeout", "GSS response timeout (GSS is out of scope).");
    }

    private PgPropertyMappings() {}

    /** Returns the mapping for a pgjdbc property name, or {@code null} if the name is unknown. */
    static Mapping get(String pgName) {
        return BY_NAME.get(pgName);
    }

    /** All known mappings, in a stable insertion order. */
    static Map<String, Mapping> all() {
        return java.util.Collections.unmodifiableMap(BY_NAME);
    }
}
