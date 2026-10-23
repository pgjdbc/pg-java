package org.postgresql;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * The single source of truth mapping pgjdbc connection-property names onto the spellings the
 * pg-java JDBC driver and core understand. {@link Driver}'s property/URL translation reads from
 * this table.
 *
 * <p>This table owns only the translation: the support classification, the core spelling, and the
 * value translator. The pgjdbc-visible metadata (default value, description) lives once in the
 * public {@link PGProperty} catalog and is resolved from it here, so the two cannot drift; a name
 * registered without a {@code PGProperty} entry fails at class load. Only names that deliberately
 * have no catalog entry (the {@code applicationName} alias, pg-java native knobs) carry local
 * metadata.
 *
 * <p>Each entry classifies a pgjdbc property as:
 *
 * <ul>
 *   <li>{@link Support#MAPPED} -- forwarded to core under {@code coreName}, with an optional value
 *       translator for enum spellings that differ (for example pgjdbc {@code extendedForPrepared}
 *       vs core {@code extended-for-prepared}).
 *   <li>{@link Support#EMULATED} -- not a simple rename; {@link Driver} synthesizes the behavior
 *       (for example {@code readOnly} is applied to the connection after connect). Emulated
 *       properties are not forwarded verbatim.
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

    /**
     * A single pgjdbc property and how pg-java handles it: {@code coreName} is non-null only for
     * MAPPED, {@code valueMapper} null means identity, {@code defaultValue} may be null.
     */
    record Mapping(
            String pgName,
            String coreName,
            UnaryOperator<String> valueMapper,
            Support support,
            String defaultValue,
            String description) {

        /** Applies the value translator (if any) to a property value. */
        String mapValue(String value) {
            if (value == null || valueMapper == null) {
                return value;
            }
            return valueMapper.apply(value);
        }
    }

    private static final Map<String, Mapping> BY_NAME = new LinkedHashMap<>();

    // The registration helpers resolve default/description from the PGProperty catalog. That is
    // safe during this class's static init only while PGProperty's own init never references
    // PgPropertyMappings (it must not, or class initialization becomes circular).

    private static void mapped(String pgName, String coreName) {
        mapped(pgName, coreName, null);
    }

    private static void mapped(String pgName, String coreName, UnaryOperator<String> valueMapper) {
        PGProperty p = catalogEntry(pgName);
        BY_NAME.put(
                pgName,
                new Mapping(pgName, coreName, valueMapper, Support.MAPPED, p.getDefaultValue(), p.getDescription()));
    }

    /** A MAPPED name that deliberately has no {@link PGProperty} entry (alias or pg-java native knob). */
    private static void mappedLocal(String pgName, String coreName, String defaultValue, String description) {
        BY_NAME.put(pgName, new Mapping(pgName, coreName, null, Support.MAPPED, defaultValue, description));
    }

    private static void emulated(String pgName) {
        PGProperty p = catalogEntry(pgName);
        BY_NAME.put(pgName, new Mapping(pgName, null, null, Support.EMULATED, p.getDefaultValue(), p.getDescription()));
    }

    private static void unsupported(String pgName) {
        PGProperty p = catalogEntry(pgName);
        BY_NAME.put(
                pgName, new Mapping(pgName, null, null, Support.UNSUPPORTED, p.getDefaultValue(), p.getDescription()));
    }

    private static PGProperty catalogEntry(String pgName) {
        PGProperty property = PGProperty.forName(pgName);
        if (property == null) {
            throw new IllegalStateException("pgjdbc property \"" + pgName + "\" has no PGProperty catalog entry");
        }
        return property;
    }

    // -- Value translators for properties whose pgjdbc spelling differs from core's. --

    private static String mapPreferQueryMode(String v) {
        return switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "extendedforprepared" -> "extended-for-prepared";
            // Closest core equivalent: extended protocol with caching enabled. Documented
            // approximation; core has no separate "cache everything" knob.
            case "extendedcacheeverything" -> "extended";
            default -> v;
        };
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
        return switch (v.trim().toLowerCase(Locale.ROOT)) {
            case "true", "on", "yes", "1" -> "on";
            default -> "off";
        };
    }

    static {
        // -- Core identity / connection --
        mapped("user", "user");
        mapped("password", "password");
        mapped("PGDBNAME", "dbname");
        mapped("PGHOST", "host");
        mapped("PGPORT", "port");
        mapped("options", "options");
        mapped("ApplicationName", "application_name");
        // Lowercase alias accepted for convenience; mirrors the ApplicationName catalog entry.
        mappedLocal(
                "applicationName",
                "application_name",
                PGProperty.APPLICATION_NAME.getDefaultValue(),
                PGProperty.APPLICATION_NAME.getDescription());

        // -- TLS --
        mapped("ssl", "ssl");
        mapped("sslmode", "sslmode");
        mapped("sslrootcert", "sslrootcert");
        mapped("sslcert", "sslcert");
        mapped("sslkey", "sslkey");
        mapped("sslpassword", "sslpassword");
        mapped("sslnegotiation", "sslnegotiation");
        mapped("channelBinding", "channel_binding");

        // -- Timeouts (all in seconds, pgjdbc semantics) --
        mapped("connectTimeout", "connect_timeout");
        mapped("loginTimeout", "loginTimeout");
        mapped("socketTimeout", "socketTimeout");
        mapped("cancelSignalTimeout", "cancelSignalTimeout");

        // -- Query mode, prepared statements, fetch --
        mapped("preferQueryMode", "preferQueryMode", PgPropertyMappings::mapPreferQueryMode);
        mapped("prepareThreshold", "prepareThreshold", PgPropertyMappings::mapPrepareThreshold);
        mapped("preparedStatementCacheQueries", "preparedStatementCacheQueries");
        mapped("defaultRowFetchSize", "defaultRowFetchSize");
        mapped("autosave", "autosave", PgPropertyMappings::mapAutosave);
        mapped("stringtype", "stringtype");
        mapped("escapeSyntaxCallMode", "escapeSyntaxCallMode");
        mapped("protocolVersion", "protocolVersion", PgPropertyMappings::mapProtocolVersion);

        // pgjdbc's socketFactory/socketFactoryArg semantics (class name, optional String ctor
        // argument, used for the main and cancel sockets) are implemented by core under the same
        // names, so the values pass through unchanged.
        mapped("socketFactory", "socketFactory");
        mapped("socketFactoryArg", "socketFactoryArg");

        // -- Multi-host --
        mapped("targetServerType", "targetServerType");
        mapped("loadBalanceHosts", "loadBalanceHosts");

        // Sent as its own startup parameter, as pgjdbc does. Folded into options as
        // "-c search_path=..." it was split on whitespace by the server, so a value such as
        // "public -c work_mem=1GB" set further GUCs.
        mapped("currentSchema", "search_path");

        // -- Emulated (synthesized by the Driver, not forwarded verbatim) --
        emulated("readOnly");
        // Read into the connection's vendor settings and applied by ServerErrorRedaction.
        emulated("logServerErrorDetail");

        // -- Recognized but not yet supported (warn + drop) --
        unsupported("readOnlyMode");
        unsupported("tcpKeepAlive");
        unsupported("tcpNoDelay");
        // pgjdbc rewrites a batched INSERT into one multi-row VALUES statement; pg-java's faithful
        // analogue is the multi-values rewrite (ADR-0016), a JDBC-layer knob the native driver reads and
        // strips before core. Map the pgjdbc boolean onto rewriteBatchUsingMultipleValues=on/off so a
        // drop-in app that sets reWriteBatchedInserts=true gets pgjdbc's actual batch path (same SQL
        // shape and plan-cache profile). pg-java's superior array rewrite is opt-in via the native
        // rewriteBatchUsingArrays property, which passes through under its own name below.
        mapped(
                "reWriteBatchedInserts",
                "rewriteBatchUsingMultipleValues",
                PgPropertyMappings::mapReWriteBatchedInserts);
        // The native array rewrite (ADR-0014) stays opt-in through the compat driver under its native
        // name and value spellings (off/on/v1): the pair passes through untouched and the native JDBC
        // layer reads and strips it exactly as it does when loaded directly.
        mappedLocal(
                "rewriteBatchUsingArrays",
                "rewriteBatchUsingArrays",
                null,
                "Rewrite batched INSERTs into one array-parameter statement "
                        + "(pg-java native rewriteBatchUsingArrays, passed through).");
        // pgjdbc takes its configuration from the URL and Properties and reads no PG* environment at
        // all, so a compat connection that inherited one would diverge from the driver it replaces --
        // and in the direction that matters, since PGSSLMODE and PGSSLROOTCERT are the environment's
        // way of weakening a connection nobody asked it to touch. Driver.connect turns this on for
        // every compat connection; naming it explicitly still wins, for an application that
        // deliberately wants the libpq behavior.
        mappedLocal(
                "ignoreEnvironment",
                "ignoreEnvironment",
                "true",
                "Ignore the PG* environment variables entirely (pg-java native; defaults to true on "
                        + "this driver, matching pgjdbc, which reads no environment).");
        // pgjdbc sends a cleartext password or MD5 digest whenever the server asks, encrypted or
        // not. pg-java's core refuses that by default (N2.9), which would change what a ported
        // application does on a jar swap -- so the drop-in keeps pgjdbc's behavior and leaves the
        // choice to the application, which can turn the gate on by naming the property.
        mappedLocal(
                "allowUnencryptedPasswordAuth",
                "allowUnencryptedPasswordAuth",
                "true",
                "Send a cleartext or MD5 credential over an unencrypted connection (pg-java native; "
                        + "defaults to true on this driver, matching pgjdbc, and false on the native driver).");
        unsupported("binaryTransfer");
        unsupported("binaryTransferEnable");
        unsupported("binaryTransferDisable");
        unsupported("sendBufferSize");
        unsupported("receiveBufferSize");
        unsupported("maxResultBuffer");
        unsupported("unknownLength");
        unsupported("disableColumnSanitiser");
        unsupported("hideUnprivilegedObjects");
        unsupported("preparedStatementCacheSizeMiB");
        unsupported("databaseMetadataCacheFields");
        unsupported("databaseMetadataCacheFieldsMiB");
        unsupported("adaptiveFetch");
        unsupported("adaptiveFetchMinimum");
        unsupported("adaptiveFetchMaximum");
        unsupported("cleanupSavepoints");

        // pg_service.conf resolution is not wired into the connect path. Core has the parser
        // (PgServiceFile) but nothing consults it, so honoring `service` would need the lookup to run
        // before the config is built -- a core change, not a rename.
        unsupported("service");

        // pgjdbc runs the connect attempt on a caller-supplied Executor so loginTimeout can interrupt
        // it. pg-java bounds the whole handshake with LoginDeadline instead, and has no pluggable
        // executor to hand these to.
        unsupported("connectExecutor");
        unsupported("connectExecutorArg");

        // pgjdbc defaults this to false and FAILS when client_encoding changes mid-session. pg-java
        // always tolerates the change: a ParameterStatus for client_encoding rebuilds the session
        // state and the decode context with it (ADR-0011). So our behavior is this property's `true`
        // setting, unconditionally, and setting it false would not be honored.
        unsupported("allowEncodingChanges");
        unsupported("loggerLevel");
        unsupported("loggerFile");
        unsupported("logUnclosedConnections");
        unsupported("assumeMinServerVersion");
        unsupported("sslfactory");
        unsupported("sslfactoryarg");
        unsupported("sslhostnameverifier");
        unsupported("sslpasswordcallback");
        unsupported("xmlFactoryFactory");
        unsupported("replication");
        unsupported("localSocketAddress");
        unsupported("hostRecheckSeconds");
        unsupported("groupStartupParameters");

        unsupported("sslResponseTimeout");
        unsupported("quoteReturningIdentifiers");
        // Handled in the compat Driver: the class is instantiated and adapted to the core
        // credential seam, so it is consumed here rather than forwarded to core.
        emulated("authenticationPluginClassName");

        // pgjdbc requireAuth and the native require_auth share libpq's method-list semantics
        // (comma-separated names, '!' to reject), so the value passes through unchanged.
        mapped("requireAuth", "require_auth");
        unsupported("classLoaderStrategy");

        // -- GSS / Kerberos / SSPI: out of scope (ADR-0004). --
        unsupported("gssEncMode");
        unsupported("sspiServiceClass");
        unsupported("gsslib");
        unsupported("jaasApplicationName");
        unsupported("jaasLogin");
        unsupported("kerberosServerName");
        unsupported("useSpnego");
        unsupported("gssResponseTimeout");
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
