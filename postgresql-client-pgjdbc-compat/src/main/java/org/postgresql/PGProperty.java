package org.postgresql;

import java.sql.DriverPropertyInfo;
import java.util.Properties;

/**
 * The pgjdbc connection-property catalog, re-implemented for source/binary compatibility with
 * {@code org.postgresql.PGProperty}. Application and test-suite code references these constants
 * directly (for example {@code PGProperty.PREPARE_THRESHOLD.getInt(props)}); this enum mirrors the
 * pgjdbc constant identifiers and property names so that code compiles and runs unchanged.
 *
 * <p>This catalog owns the pgjdbc-visible metadata: each property's name, default value, and
 * description (mirroring pgjdbc's documented values). How a property is translated when connecting
 * -- honored, emulated, or ignored, and under which core spelling -- is {@link PgPropertyMappings}'
 * concern, which derives its default/description from this catalog so the two cannot drift (a
 * mapping registered without a constant here fails at class load; the reverse is asserted by a
 * test). This type's own initializer must never reference {@link PgPropertyMappings}, or class
 * initialization becomes circular.
 */
public enum PGProperty {
    USER("user", null, "Username to connect to the database as.", true),
    PASSWORD("password", null, "Password to use when authenticating."),
    PG_DBNAME("PGDBNAME", null, "Database name to connect to."),
    PG_HOST("PGHOST", null, "Hostname of the PostgreSQL server."),
    PG_PORT("PGPORT", null, "Port of the PostgreSQL server."),
    SERVICE("service", null, "Connection service name to look up in pg_service.conf."),
    OPTIONS("options", null, "Server command-line options sent at connect."),
    APPLICATION_NAME("ApplicationName", null, "Name of the application using the connection."),

    SSL("ssl", null, "Require an SSL connection (validates certificate and hostname)."),
    SSL_MODE("sslmode", null, "TLS policy: disable, allow, prefer, require, verify-ca, verify-full."),
    SSL_FACTORY("sslfactory", null, "Class name of an SSLSocketFactory to use."),
    SSL_FACTORY_ARG("sslfactoryarg", null, "Argument forwarded to the SSLSocketFactory constructor."),
    SSL_HOSTNAME_VERIFIER("sslhostnameverifier", null, "Class name of a custom HostnameVerifier."),
    SSL_CERT("sslcert", null, "Path to the client certificate file."),
    SSL_KEY("sslkey", null, "Path to the client key file."),
    SSL_ROOT_CERT("sslrootcert", null, "Path to the root certificate file."),
    SSL_PASSWORD("sslpassword", null, "Passphrase for an encrypted client key."),
    SSL_PASSWORD_CALLBACK("sslpasswordcallback", null, "Class name of a callback supplying the key passphrase."),
    SSL_RESPONSE_TIMEOUT("sslResponseTimeout", "5000", "Milliseconds to wait for the SSLRequest response."),
    SSL_NEGOTIATION("sslnegotiation", "postgres", "TLS initiation: postgres or direct."),
    CHANNEL_BINDING("channelBinding", "prefer", "SCRAM channel binding: disable, prefer, require."),

    CONNECT_TIMEOUT("connectTimeout", "10", "Connection establishment timeout, in seconds."),
    SOCKET_TIMEOUT("socketTimeout", "0", "Socket read timeout, in seconds (0 = no timeout)."),
    LOGIN_TIMEOUT("loginTimeout", "0", "Authentication phase timeout, in seconds."),
    CONNECT_EXECUTOR("connectExecutor", null, "Executor class used to run connection attempts under loginTimeout."),
    CONNECT_EXECUTOR_ARG("connectExecutorArg", null, "Argument forwarded to the connectExecutor constructor."),
    CANCEL_SIGNAL_TIMEOUT("cancelSignalTimeout", "10", "Query-cancel signal timeout, in seconds."),
    TCP_KEEP_ALIVE("tcpKeepAlive", "false", "Enable TCP keepalive."),
    TCP_NO_DELAY("tcpNoDelay", "true", "Disable Nagle's algorithm."),
    SOCKET_FACTORY("socketFactory", null, "Class name of a javax.net.SocketFactory for socket creation."),
    SOCKET_FACTORY_ARG("socketFactoryArg", null, "Argument forwarded to the SocketFactory constructor."),
    SEND_BUFFER_SIZE("sendBufferSize", "-1", "Socket send buffer size."),
    RECEIVE_BUFFER_SIZE("receiveBufferSize", "-1", "Socket receive buffer size."),
    LOCAL_SOCKET_ADDRESS("localSocketAddress", null, "Local address to bind the client socket to."),

    // Default "3" mirrors pgjdbc: the driver speaks only protocol v3, and TestUtil/DataSource setup reads
    // PROTOCOL_VERSION.getInt(...), which parseInt(null)s (NumberFormatException) without a default.
    PROTOCOL_VERSION("protocolVersion", "3", "Force a protocol version.", false, "3"),
    PREFER_QUERY_MODE(
            "preferQueryMode",
            "extended",
            "Query mode: simple, extended, extendedForPrepared, extendedCacheEverything.",
            false,
            "simple",
            "extended",
            "extendedForPrepared",
            "extendedCacheEverything"),
    PREPARE_THRESHOLD(
            "prepareThreshold",
            Integer.toString(VendorSettings.DEFAULT_PREPARE_THRESHOLD),
            "Executions before a statement is server-prepared."),
    PREPARED_STATEMENT_CACHE_QUERIES("preparedStatementCacheQueries", "256", "Server-prepared statements cached."),
    PREPARED_STATEMENT_CACHE_SIZE_MIB("preparedStatementCacheSizeMiB", "5", "Prepared-statement cache budget (MiB)."),
    DATABASE_METADATA_CACHE_FIELDS("databaseMetadataCacheFields", "65536", "Metadata field cache size (count)."),
    DATABASE_METADATA_CACHE_FIELDS_MIB("databaseMetadataCacheFieldsMiB", "5", "Metadata field cache budget (MiB)."),
    DEFAULT_ROW_FETCH_SIZE("defaultRowFetchSize", "0", "Default fetch size for parameterized queries."),
    ADAPTIVE_FETCH("adaptiveFetch", "false", "Adaptively size fetches from row width."),
    ADAPTIVE_FETCH_MINIMUM("adaptiveFetchMinimum", "0", "Minimum adaptive fetch size."),
    ADAPTIVE_FETCH_MAXIMUM("adaptiveFetchMaximum", "-1", "Maximum adaptive fetch size."),
    MAX_RESULT_BUFFER("maxResultBuffer", null, "Maximum buffered result size."),

    BINARY_TRANSFER("binaryTransfer", "true", "Use binary wire format where possible."),
    BINARY_TRANSFER_ENABLE("binaryTransferEnable", "", "OIDs to force binary transfer for."),
    BINARY_TRANSFER_DISABLE("binaryTransferDisable", "", "OIDs to force text transfer for."),
    STRING_TYPE("stringtype", null, "Type sent for String parameters: varchar or unspecified."),
    UNKNOWN_LENGTH("unknownLength", String.valueOf(Integer.MAX_VALUE), "Display size for unknown-length types."),
    DISABLE_COLUMN_SANITISER("disableColumnSanitiser", "false", "Skip lower-casing of column labels."),

    CURRENT_SCHEMA("currentSchema", null, "Schema search path to set on connect."),
    TARGET_SERVER_TYPE("targetServerType", "any", "Server selection: any, primary, secondary, ..."),
    LOAD_BALANCE_HOSTS("loadBalanceHosts", "false", "Randomize the host connection order."),
    HOST_RECHECK_SECONDS("hostRecheckSeconds", "10", "How long to cache multi-host status."),

    READ_ONLY("readOnly", "false", "Put the connection into read-only mode."),
    READ_ONLY_MODE("readOnlyMode", "transaction", "Read-only enforcement: ignore, transaction, always."),
    ASSUME_MIN_SERVER_VERSION("assumeMinServerVersion", null, "Assume a minimum server version."),
    AUTOSAVE("autosave", "never", "Savepoint mode in transactions: never, always, conservative."),
    CLEANUP_SAVEPOINTS("cleanupSavepoints", "false", "Release autosave savepoints eagerly."),
    ALLOW_ENCODING_CHANGES("allowEncodingChanges", "false", "Allow client_encoding to change mid-session."),
    REWRITE_BATCHED_INSERTS("reWriteBatchedInserts", "false", "Rewrite batched INSERTs as multi-row."),
    ESCAPE_SYNTAX_CALL_MODE(
            "escapeSyntaxCallMode", "select", "How {call} is translated: select, callIfNoReturn, call."),
    HIDE_UNPRIVILEGED_OBJECTS("hideUnprivilegedObjects", "false", "Hide inaccessible objects in metadata."),
    QUOTE_RETURNING_IDENTIFIERS("quoteReturningIdentifiers", "true", "Quote identifiers in RETURNING clauses."),
    XML_FACTORY_FACTORY("xmlFactoryFactory", "", "Class name of a custom XML factory."),
    REPLICATION("replication", null, "Open the connection in replication mode."),

    LOG_UNCLOSED_CONNECTIONS("logUnclosedConnections", "false", "Log stack traces of unclosed connections."),
    LOG_SERVER_ERROR_DETAIL("logServerErrorDetail", "true", "Include server error detail in messages/logs."),
    LOGGER_LEVEL("loggerLevel", null, "pgjdbc logging level (pg-java logs via SLF4J)."),
    LOGGER_FILE("loggerFile", null, "pgjdbc log file (pg-java logs via SLF4J)."),

    AUTHENTICATION_PLUGIN_CLASS_NAME("authenticationPluginClassName", null, "Custom authentication plugin class."),
    REQUIRE_AUTH(
            "requireAuth",
            null,
            "Comma-separated list of acceptable authentication methods ('!' prefix rejects a method)."),
    CLASS_LOADER_STRATEGY(
            "classLoaderStrategy",
            "driver-first",
            "Classloader search order when loading a class named by a connection property."),
    GSS_ENC_MODE("gssEncMode", "allow", "GSSAPI transport encryption mode (out of scope)."),
    GSS_LIB("gsslib", "auto", "GSSAPI library selection (out of scope)."),
    GSS_RESPONSE_TIMEOUT("gssResponseTimeout", "5000", "GSS response timeout (out of scope)."),
    JAAS_APPLICATION_NAME("jaasApplicationName", null, "JAAS application name (out of scope)."),
    JAAS_LOGIN("jaasLogin", "true", "Whether to perform a JAAS login (out of scope)."),
    KERBEROS_SERVER_NAME("kerberosServerName", null, "Kerberos service principal (out of scope)."),
    USE_SPNEGO("useSpnego", "false", "Use SPNEGO for GSS (out of scope)."),
    SSPI_SERVICE_CLASS("sspiServiceClass", "POSTGRES", "SSPI service class (out of scope)."),

    GROUP_STARTUP_PARAMETERS("groupStartupParameters", "false", "Group startup parameters in the startup message.");

    private final String name;
    private final String defaultValue;
    private final boolean required;
    private final String description;
    private final String[] choices;

    PGProperty(String name, String defaultValue, String description) {
        this(name, defaultValue, description, false);
    }

    PGProperty(String name, String defaultValue, String description, boolean required, String... choices) {
        this.name = name;
        this.defaultValue = defaultValue;
        this.required = required;
        this.description = description;
        this.choices = choices;
    }

    /** The property's name as it appears in URLs and {@link Properties}. */
    public String getName() {
        return name;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public boolean isRequired() {
        return required;
    }

    public String getDescription() {
        return description;
    }

    public String[] getChoices() {
        return choices;
    }

    /** Returns the value from {@code properties}, or the default if absent. */
    public String getOrDefault(Properties properties) {
        return properties.getProperty(name, defaultValue);
    }

    /**
     * Returns the value from {@code properties}, or the default if absent.
     *
     * @deprecated use {@link #getOrDefault(Properties)}; retained for source compatibility with
     *     pgjdbc, which deprecated this in favor of {@code getOrDefault}.
     */
    @Deprecated
    public String get(Properties properties) {
        return getOrDefault(properties);
    }

    /** Returns the value explicitly set in {@code properties}, or {@code null} if absent. */
    public String getSetString(Properties properties) {
        return properties.getProperty(name);
    }

    public void set(Properties properties, String value) {
        if (value == null) {
            properties.remove(name);
        } else {
            properties.setProperty(name, value);
        }
    }

    public void set(Properties properties, boolean value) {
        properties.setProperty(name, Boolean.toString(value));
    }

    public void set(Properties properties, int value) {
        properties.setProperty(name, Integer.toString(value));
    }

    public boolean getBoolean(Properties properties) {
        return Boolean.parseBoolean(getOrDefault(properties));
    }

    /** Parses the value (or default) as an int. */
    public int getInt(Properties properties) {
        return Integer.parseInt(getOrDefault(properties));
    }

    /** Parses the value (or default) as an Integer, or {@code null} if neither is set. */
    public Integer getInteger(Properties properties) {
        String value = getOrDefault(properties);
        return value == null ? null : Integer.valueOf(value);
    }

    /** Whether the property is explicitly present in {@code properties}. */
    public boolean isPresent(Properties properties) {
        return getSetString(properties) != null;
    }

    public DriverPropertyInfo toDriverPropertyInfo(Properties properties) {
        DriverPropertyInfo info = new DriverPropertyInfo(name, getOrDefault(properties));
        info.required = required;
        info.description = description;
        info.choices = choices != null && choices.length > 0 ? choices.clone() : null;
        return info;
    }

    /** Looks up a property constant by its property name, or {@code null} if none matches. */
    public static PGProperty forName(String name) {
        for (PGProperty property : values()) {
            if (property.name.equals(name)) {
                return property;
            }
        }
        return null;
    }
}
