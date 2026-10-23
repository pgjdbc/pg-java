package org.postgresql.client.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.internal.Redaction;

/**
 * An immutable connection configuration, built via {@link #builder()} (ADR-0006).
 *
 * <p>Holds the target hosts, database and user, a clearable {@link Secret} password,
 * startup/runtime parameters and {@code options}, the protocol-version and TLS
 * policies, timeouts, and size limits. Secrets are never revealed by
 * {@link #toString()} (ADR-0010).
 *
 * <p>Multi-host configurations are supported: the hosts are tried in order (optionally
 * shuffled when {@code loadBalanceHosts} is set) with failover, filtered by
 * {@code targetServerType}. See {@link PgConnections#connect}.
 */
public final class PgConnectionConfig {

    private final List<HostAndPort> hosts;
    private final String database;
    private final String user;
    private final @Nullable Secret password;
    private final @Nullable String applicationName;
    private final Map<String, String> runtimeParameters;
    private final @Nullable String options;
    private final ProtocolVersionPolicy protocolVersionPolicy;
    private final SslMode sslMode;
    private final SslConfig sslConfig;
    private final SslNegotiation sslNegotiation;
    private final ChannelBindingMode channelBinding;
    private final @Nullable RequireAuth requireAuth;
    private final StringType stringType;
    private final EscapeSyntaxCallMode escapeSyntaxCallMode;
    private final QueryMode queryMode;
    private final int defaultFetchSize;
    private final int prepareThreshold;
    private final int preparedStatementCacheQueries;
    private final Autosave autosave;
    private final TargetServerType targetServerType;
    private final boolean loadBalanceHosts;
    private final @Nullable Duration connectTimeout;
    private final @Nullable Duration loginTimeout;
    private final @Nullable Duration socketTimeout;
    private final @Nullable Duration queryTimeout;
    private final @Nullable Duration cancelTimeout;
    private final @Nullable String socketFactory;
    private final @Nullable String socketFactoryArg;
    private final SizeLimits sizeLimits;
    private final boolean forceSessionDefaults;
    private final boolean allowUnencryptedPasswordAuth;
    private final List<Codec<?>> codecs;

    private PgConnectionConfig(Builder builder) {
        this.hosts = List.copyOf(builder.hosts);
        this.user = Objects.requireNonNull(builder.user, "build() requires a user");
        this.database = builder.database != null ? builder.database : this.user;
        this.password = builder.password;
        this.applicationName = builder.applicationName;
        this.runtimeParameters = Map.copyOf(builder.runtimeParameters);
        this.options = builder.options;
        this.protocolVersionPolicy = builder.protocolVersionPolicy;
        this.sslMode = builder.sslMode;
        this.sslConfig = builder.sslConfig;
        this.sslNegotiation = builder.sslNegotiation;
        this.channelBinding = builder.channelBinding;
        this.requireAuth = builder.requireAuth;
        this.stringType = builder.stringType;
        this.escapeSyntaxCallMode = builder.escapeSyntaxCallMode;
        this.queryMode = builder.queryMode;
        this.defaultFetchSize = builder.defaultFetchSize;
        this.prepareThreshold = builder.prepareThreshold;
        this.preparedStatementCacheQueries = builder.preparedStatementCacheQueries;
        this.autosave = builder.autosave;
        this.targetServerType = builder.targetServerType;
        this.loadBalanceHosts = builder.loadBalanceHosts;
        this.connectTimeout = builder.connectTimeout;
        this.loginTimeout = builder.loginTimeout;
        this.socketTimeout = builder.socketTimeout;
        this.queryTimeout = builder.queryTimeout;
        this.cancelTimeout = builder.cancelTimeout;
        this.socketFactory = builder.socketFactory;
        this.socketFactoryArg = builder.socketFactoryArg;
        this.sizeLimits = builder.sizeLimits;
        this.forceSessionDefaults = builder.forceSessionDefaults;
        this.allowUnencryptedPasswordAuth = builder.allowUnencryptedPasswordAuth;
        this.codecs = List.copyOf(builder.codecs);
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<HostAndPort> hosts() {
        return hosts;
    }

    public HostAndPort firstHost() {
        return hosts.get(0);
    }

    public boolean isMultiHost() {
        return hosts.size() > 1;
    }

    public String database() {
        return database;
    }

    public String user() {
        return user;
    }

    public @Nullable Secret password() {
        return password;
    }

    public @Nullable String applicationName() {
        return applicationName;
    }

    public Map<String, String> runtimeParameters() {
        return runtimeParameters;
    }

    public @Nullable String options() {
        return options;
    }

    public ProtocolVersionPolicy protocolVersionPolicy() {
        return protocolVersionPolicy;
    }

    public SslMode sslMode() {
        return sslMode;
    }

    public SslConfig sslConfig() {
        return sslConfig;
    }

    public SslNegotiation sslNegotiation() {
        return sslNegotiation;
    }

    public ChannelBindingMode channelBinding() {
        return channelBinding;
    }

    /** The require_auth policy, or {@code null} when any method the server requests is accepted. */
    public @Nullable RequireAuth requireAuth() {
        return requireAuth;
    }

    /** How String query parameters are typed on the wire (default varchar). */
    public StringType stringType() {
        return stringType;
    }

    /** How a JDBC {@code {call ...}} escape is translated to SQL (default select). */
    public EscapeSyntaxCallMode escapeSyntaxCallMode() {
        return escapeSyntaxCallMode;
    }

    /** The preferred query-protocol mode (default extended). */
    public QueryMode queryMode() {
        return queryMode;
    }

    /** The default fetch size for parameterized queries (0 = fetch the whole result at once). */
    public int defaultFetchSize() {
        return defaultFetchSize;
    }

    /** Server-prepare a statement after this many executions; 0 disables server-prepared statements. */
    public int prepareThreshold() {
        return prepareThreshold;
    }

    /** Max server-prepared statements cached per connection; 0 disables the cache. */
    public int preparedStatementCacheQueries() {
        return preparedStatementCacheQueries;
    }

    /** The autosave mode for statements inside an explicit transaction (default never). */
    public Autosave autosave() {
        return autosave;
    }

    /** Which server (by read-only state) to select among multiple hosts (default any). */
    public TargetServerType targetServerType() {
        return targetServerType;
    }

    /** Whether to try the configured hosts in a random order to spread load (default false). */
    public boolean loadBalanceHosts() {
        return loadBalanceHosts;
    }

    public @Nullable Duration connectTimeout() {
        return connectTimeout;
    }

    public @Nullable Duration loginTimeout() {
        return loginTimeout;
    }

    public @Nullable Duration socketTimeout() {
        return socketTimeout;
    }

    public @Nullable Duration queryTimeout() {
        return queryTimeout;
    }

    public @Nullable Duration cancelTimeout() {
        return cancelTimeout;
    }

    /**
     * Class name of a {@link javax.net.SocketFactory} used to create the plain TCP socket (unix
     * sockets, proxies, test fault injection), or {@code null} for a plain {@code new Socket()}.
     * Instantiated per connection attempt with {@link #socketFactoryArg()} when that is set.
     *
     * <p>This trusts the classpath: whoever sets the property picks which {@code SocketFactory}
     * subclass on it runs, and with what argument. Only a class that is such a subclass is ever
     * initialized, so naming any other class does nothing, but the property belongs with the rest
     * of the deployer's configuration and should not be taken from a less trusted source, such as
     * a URL an end user can edit.
     */
    public @Nullable String socketFactory() {
        return socketFactory;
    }

    /** The String constructor argument for {@link #socketFactory()}, or {@code null} for no-arg. */
    public @Nullable String socketFactoryArg() {
        return socketFactoryArg;
    }

    public SizeLimits sizeLimits() {
        return sizeLimits;
    }

    public boolean forceSessionDefaults() {
        return forceSessionDefaults;
    }

    /**
     * Whether a password-derived credential may cross an unencrypted channel. Off by default: when
     * the server asks for {@code password} or {@code md5} over a TCP connection with no TLS, the
     * driver refuses instead of disclosing (the credential is what an interceptor is there for, and
     * the server -- or an interceptor posing as one -- chooses the method). SCRAM is unaffected,
     * since no password crosses the wire, and Unix sockets are exempt. Set this to keep the libpq
     * and pgjdbc behavior of sending it anyway; the pgjdbc compatibility layer sets it for you.
     */
    public boolean allowUnencryptedPasswordAuth() {
        return allowUnencryptedPasswordAuth;
    }

    /** Application-supplied codecs registered on every connection opened with this config (C10.11). */
    public List<Codec<?>> codecs() {
        return codecs;
    }

    @Override
    public String toString() {
        return "PgConnectionConfig{hosts=" + hosts
                + ", database=" + database
                + ", user=" + user
                + ", password=" + (password != null ? Redaction.REDACTED : "null")
                + ", applicationName=" + applicationName
                + ", sslMode=" + sslMode
                + ", channelBinding=" + channelBinding
                + ", protocolVersionPolicy=" + protocolVersionPolicy
                + "}";
    }

    /** Mutable builder for {@link PgConnectionConfig}. */
    public static final class Builder {

        private final List<HostAndPort> hosts = new ArrayList<>();
        private @Nullable String database;
        private @Nullable String user;
        private @Nullable Secret password;
        private @Nullable String applicationName;
        private final Map<String, String> runtimeParameters = new LinkedHashMap<>();
        private @Nullable String options;
        private ProtocolVersionPolicy protocolVersionPolicy = ProtocolVersionPolicy.V3_0;
        private SslMode sslMode = SslMode.PREFER;
        private SslConfig sslConfig = SslConfig.defaults();
        private SslNegotiation sslNegotiation = SslNegotiation.POSTGRES;
        private ChannelBindingMode channelBinding = ChannelBindingMode.PREFER;
        private @Nullable RequireAuth requireAuth;
        private StringType stringType = StringType.VARCHAR;
        private EscapeSyntaxCallMode escapeSyntaxCallMode = EscapeSyntaxCallMode.SELECT;
        private QueryMode queryMode = QueryMode.EXTENDED;
        private int defaultFetchSize;
        private int prepareThreshold = 5;
        private int preparedStatementCacheQueries = 256;
        private Autosave autosave = Autosave.NEVER;
        private TargetServerType targetServerType = TargetServerType.ANY;
        private boolean loadBalanceHosts;
        private @Nullable Duration connectTimeout;
        private @Nullable Duration loginTimeout;
        private @Nullable Duration socketTimeout;
        private @Nullable Duration queryTimeout;
        private @Nullable Duration cancelTimeout;
        private @Nullable String socketFactory;
        private @Nullable String socketFactoryArg;
        private SizeLimits sizeLimits = SizeLimits.defaults();
        private boolean forceSessionDefaults = true;
        private boolean allowUnencryptedPasswordAuth;
        private final List<Codec<?>> codecs = new ArrayList<>();

        private Builder() {}

        public Builder host(String host) {
            return host(HostAndPort.of(host));
        }

        public Builder host(String host, int port) {
            return host(new HostAndPort(host, port));
        }

        public Builder host(HostAndPort hostAndPort) {
            this.hosts.add(hostAndPort);
            return this;
        }

        public Builder database(String database) {
            this.database = database;
            return this;
        }

        public Builder user(String user) {
            this.user = user;
            return this;
        }

        public Builder password(Secret password) {
            this.password = password;
            return this;
        }

        public Builder password(char[] password) {
            this.password = Secret.of(password);
            return this;
        }

        public Builder password(String password) {
            this.password = Secret.copyOf(password);
            return this;
        }

        public Builder applicationName(String applicationName) {
            this.applicationName = applicationName;
            return this;
        }

        public Builder runtimeParameter(String name, String value) {
            this.runtimeParameters.put(name, value);
            return this;
        }

        public Builder options(String options) {
            this.options = options;
            return this;
        }

        public Builder protocolVersionPolicy(ProtocolVersionPolicy protocolVersionPolicy) {
            this.protocolVersionPolicy = protocolVersionPolicy;
            return this;
        }

        public Builder sslMode(SslMode sslMode) {
            this.sslMode = sslMode;
            return this;
        }

        public Builder sslConfig(SslConfig sslConfig) {
            this.sslConfig = sslConfig != null ? sslConfig : SslConfig.defaults();
            return this;
        }

        public Builder sslNegotiation(SslNegotiation sslNegotiation) {
            this.sslNegotiation = sslNegotiation;
            return this;
        }

        public Builder channelBinding(ChannelBindingMode channelBinding) {
            this.channelBinding = channelBinding;
            return this;
        }

        public Builder requireAuth(RequireAuth requireAuth) {
            this.requireAuth = requireAuth;
            return this;
        }

        public Builder stringType(StringType stringType) {
            this.stringType = stringType != null ? stringType : StringType.VARCHAR;
            return this;
        }

        public Builder escapeSyntaxCallMode(EscapeSyntaxCallMode escapeSyntaxCallMode) {
            this.escapeSyntaxCallMode =
                    escapeSyntaxCallMode != null ? escapeSyntaxCallMode : EscapeSyntaxCallMode.SELECT;
            return this;
        }

        public Builder queryMode(QueryMode queryMode) {
            this.queryMode = queryMode != null ? queryMode : QueryMode.EXTENDED;
            return this;
        }

        public Builder defaultFetchSize(int defaultFetchSize) {
            if (defaultFetchSize < 0) {
                throw new PgConfigurationException("defaultFetchSize must be >= 0");
            }
            this.defaultFetchSize = defaultFetchSize;
            return this;
        }

        public Builder prepareThreshold(int prepareThreshold) {
            if (prepareThreshold < 0) {
                throw new PgConfigurationException("prepareThreshold must be >= 0");
            }
            this.prepareThreshold = prepareThreshold;
            return this;
        }

        public Builder preparedStatementCacheQueries(int preparedStatementCacheQueries) {
            if (preparedStatementCacheQueries < 0) {
                throw new PgConfigurationException("preparedStatementCacheQueries must be >= 0");
            }
            this.preparedStatementCacheQueries = preparedStatementCacheQueries;
            return this;
        }

        public Builder autosave(Autosave autosave) {
            this.autosave = autosave != null ? autosave : Autosave.NEVER;
            return this;
        }

        /**
         * Configures the connection for transaction-pooling middleware (PgBouncer and similar,
         * ADR-0013): unnamed-only query mode with the named-statement cache disabled, so no
         * server-side statement state accumulates across pooled transactions. Features that rely
         * on session state (named prepared statements, LISTEN/NOTIFY, session GUCs spanning
         * statements, advisory locks, WITH HOLD cursors) remain unavailable under such poolers.
         */
        public Builder targetServerType(TargetServerType targetServerType) {
            this.targetServerType = targetServerType != null ? targetServerType : TargetServerType.ANY;
            return this;
        }

        public Builder loadBalanceHosts(boolean loadBalanceHosts) {
            this.loadBalanceHosts = loadBalanceHosts;
            return this;
        }

        public Builder poolerCompatible() {
            this.queryMode = QueryMode.UNNAMED_ONLY;
            this.prepareThreshold = 0;
            this.preparedStatementCacheQueries = 0;
            return this;
        }

        public Builder connectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        public Builder loginTimeout(Duration loginTimeout) {
            this.loginTimeout = loginTimeout;
            return this;
        }

        public Builder socketTimeout(Duration socketTimeout) {
            this.socketTimeout = socketTimeout;
            return this;
        }

        public Builder queryTimeout(Duration queryTimeout) {
            this.queryTimeout = queryTimeout;
            return this;
        }

        public Builder cancelTimeout(Duration cancelTimeout) {
            this.cancelTimeout = cancelTimeout;
            return this;
        }

        /** Class name of a {@link javax.net.SocketFactory} used to create the plain TCP socket. */
        public Builder socketFactory(String socketFactory) {
            this.socketFactory = socketFactory;
            return this;
        }

        /** The String constructor argument for {@link #socketFactory(String)}. */
        public Builder socketFactoryArg(String socketFactoryArg) {
            this.socketFactoryArg = socketFactoryArg;
            return this;
        }

        public Builder sizeLimits(SizeLimits sizeLimits) {
            this.sizeLimits = sizeLimits;
            return this;
        }

        public Builder forceSessionDefaults(boolean forceSessionDefaults) {
            this.forceSessionDefaults = forceSessionDefaults;
            return this;
        }

        /** Allows a cleartext or MD5 credential over an unencrypted channel (see the accessor). */
        public Builder allowUnencryptedPasswordAuth(boolean allowUnencryptedPasswordAuth) {
            this.allowUnencryptedPasswordAuth = allowUnencryptedPasswordAuth;
            return this;
        }

        /** Registers an application-supplied codec (C10.11), applied to every connection opened. */
        public Builder codec(Codec<?> codec) {
            this.codecs.add(codec);
            return this;
        }

        public PgConnectionConfig build() {
            if (hosts.isEmpty()) {
                throw new PgConfigurationException("at least one host is required");
            }
            if (user == null || user.isBlank()) {
                throw new PgConfigurationException("user is required");
            }
            // These go out as NUL-terminated strings, so an embedded NUL cannot be sent. The wire
            // encoder refuses one too, but as an IllegalArgumentException from the middle of the
            // connect; refusing it here makes it a configuration error the JDBC layer reports.
            requireNoNul("user", user);
            requireNoNul("database", database);
            requireNoNul("application_name", applicationName);
            requireNoNul("options", options);
            runtimeParameters.forEach((name, value) -> {
                requireNoNul("a runtime parameter name", name);
                requireNoNul("runtime parameter " + name, value);
            });
            if (password != null) {
                for (char c : password.chars()) {
                    if (c == '\0') {
                        throw new PgConfigurationException("password contains an embedded NUL");
                    }
                }
            }
            return new PgConnectionConfig(this);
        }

        private static void requireNoNul(String what, @Nullable String value) {
            if (value != null && value.indexOf('\0') >= 0) {
                throw new PgConfigurationException(what + " contains an embedded NUL");
            }
        }
    }
}
