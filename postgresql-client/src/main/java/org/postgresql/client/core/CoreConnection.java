package org.postgresql.client.core;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecContext;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.core.codec.Codecs;
import org.postgresql.client.core.internal.ResultFormatPolicy;
import org.postgresql.client.core.internal.ServerErrors;
import org.postgresql.client.core.internal.SqlStates;
import org.postgresql.client.core.internal.StartupResult;
import org.postgresql.client.core.internal.WireChannel;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.message.BackendKeyData;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.Bind;
import org.postgresql.client.protocol.message.BindComplete;
import org.postgresql.client.protocol.message.Close;
import org.postgresql.client.protocol.message.CloseComplete;
import org.postgresql.client.protocol.message.CommandComplete;
import org.postgresql.client.protocol.message.CopyFail;
import org.postgresql.client.protocol.message.CopyInResponse;
import org.postgresql.client.protocol.message.DataRow;
import org.postgresql.client.protocol.message.Describe;
import org.postgresql.client.protocol.message.EmptyQueryResponse;
import org.postgresql.client.protocol.message.ErrorResponse;
import org.postgresql.client.protocol.message.Execute;
import org.postgresql.client.protocol.message.Flush;
import org.postgresql.client.protocol.message.FrontendMessage;
import org.postgresql.client.protocol.message.FunctionCall;
import org.postgresql.client.protocol.message.FunctionCallResponse;
import org.postgresql.client.protocol.message.NoData;
import org.postgresql.client.protocol.message.NoticeResponse;
import org.postgresql.client.protocol.message.NotificationResponse;
import org.postgresql.client.protocol.message.ParameterDescription;
import org.postgresql.client.protocol.message.ParameterStatus;
import org.postgresql.client.protocol.message.Parse;
import org.postgresql.client.protocol.message.ParseComplete;
import org.postgresql.client.protocol.message.Query;
import org.postgresql.client.protocol.message.ReadyForQuery;
import org.postgresql.client.protocol.message.RowDescription;
import org.postgresql.client.protocol.message.Sync;
import org.postgresql.client.protocol.message.Terminate;
import org.postgresql.client.protocol.message.TransactionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A live, post-startup PostgreSQL connection: the established session over a
 * {@link WireChannel}. This minimal form (C6.2) exposes the negotiated session state and
 * lifecycle; the simple-query executor and the full {@link PgConnection} surface are
 * layered on in C6.3 and later.
 *
 * <p>Single-threaded per use; not shared across threads (ADR-0005).
 */
final class CoreConnection implements PgConnection {

    private static final Logger LOG = LoggerFactory.getLogger(CoreConnection.class);

    private final WireChannel channel;
    private final PgConnectionConfig config;
    private final StartupResult startup;
    private final HostAndPort connectedHost;
    private final PgConnectionListener listener;
    private final Capabilities capabilities;
    private final Map<String, String> runtimeParameters;
    private final CodecRegistry codecs = Codecs.defaultRegistry();
    private final TypeCache typeCache = new TypeCache(this, codecs);
    private final ResultFormatPolicy resultFormatPolicy = ResultFormatPolicy.TEXT;
    private final int prepareThreshold;
    // Null when the statement cache is disabled (prepareThreshold 0, cache size 0, or a query
    // mode that forbids named statements); every use is guarded on that.
    private final @Nullable PreparedStatementCache statementCache;
    private @Nullable SessionState sessionState;
    // Cached decode context, rebuilt only when sessionState (an immutable record) is replaced.
    private @Nullable SessionState codecContextSource;
    private @Nullable CodecContext cachedCodecContext;
    // Single-entry memo for the prepared-statement cache key (N5.7 P9): the same statement executed
    // repeatedly passes the same SQL reference with the same parameter-type OIDs and search_path, so
    // this reuses the last key instead of rebuilding it (StringBuilder + toString) on every execute.
    // Purely a string-building optimization -- the key is only reused when (sql, search_path, OIDs)
    // all match, so it always equals what cacheKey(...) would build and can never cause a wrong hit.
    // Single-threaded per connection (ADR-0005), so no synchronization.
    private @Nullable String lastCacheKeySql;
    private @Nullable String lastCacheKeySearchPath;
    private int @Nullable [] lastCacheKeyOids;
    private @Nullable String lastCacheKey;
    private TransactionStatus transactionStatus;
    private boolean open = true;
    // The thread inside a wire conversation, or null when the connection is idle. A connection
    // carries one operation at a time (ADR-0005). requireIdle() reports the misuse a user can be
    // told about (a still-open result stream), but it only reads this field, so two threads
    // entering an idle connection together would both pass it; claimWire() takes the connection
    // with a compare-and-set immediately before the first message of a conversation goes out, so
    // one of them wins and the other gets a clean exception instead of interleaving message
    // sequences over the shared encoder. Atomic rather than volatile because cancel() and close()
    // read it from other threads, and because the claim itself must be indivisible.
    private final AtomicReference<@Nullable Thread> wireOwner = new AtomicReference<>();
    private volatile boolean broken; // volatile: the background notification listener marks broken
    private boolean autoCommit = true;
    private boolean autosaveActive;
    private @Nullable IsolationLevel isolationLevel;
    private boolean readOnly;
    private int statementCounter;
    // The background notification listener thread mutates warnings and runtimeParameters via
    // onNotice/applyParameterStatus while the owner thread reads them (getWarnings, parameters(),
    // the cache-key search_path lookup), so both are lock-free concurrent collections -- a plain
    // ArrayList/LinkedHashMap would throw ConcurrentModificationException or tear (A12-M17). These
    // avoid the synchronized monitors ADR-0001 keeps off the driver's paths so virtual threads never
    // pin; ConcurrentHashMap trades the parameters' insertion order for lock-free access. The
    // warnings are a linked queue, not a copy-on-write array, so a NOTICE storm appends in O(1)
    // instead of copying the whole chain per notice (finding-2026-07-15 F8).
    private final Queue<PgNotice> warnings = new ConcurrentLinkedQueue<>();
    // Both queues are filled by the server and drained by the application, so an application that
    // never drains lets a chatty server allocate without limit -- a RAISE NOTICE loop, or a NOTIFY
    // firehose on a connection that stops polling. Past the cap the oldest entry is dropped, which
    // is lossy but bounded, and said out loud once per connection rather than silently.
    private static final int MAX_RETAINED_NOTICES = 65_536;
    private static final int MAX_RETAINED_NOTIFICATIONS = 65_536;
    private boolean warnedAboutDroppedNotices;
    private boolean warnedAboutDroppedNotifications;
    // How many notices were dropped from the head since the last clearWarnings(). The JDBC layer
    // marks a statement's position in the chain by count, so it needs this to know where the
    // retained chain actually starts.
    private final AtomicInteger droppedWarnings = new AtomicInteger();
    // The queue's length, maintained alongside it: the listener thread can append while the owner
    // thread reads, and ConcurrentLinkedQueue.size() is a walk, not a field.
    private final AtomicInteger warningCount = new AtomicInteger();
    private final Queue<PgNotification> notifications = new ArrayDeque<>();
    // Names of server statements a deallocate could not send because the connection was busy or
    // listening; drained when it next returns to idle so they do not leak until reset/close (F2).
    private final Set<String> pendingDeallocations = new LinkedHashSet<>();
    private volatile @Nullable Consumer<PgNotification> notificationHandler;

    /** Client-side query-timeout arming/escalation; package-visible as a unit-test seam. */
    final QueryTimeoutController queryTimeouts = new QueryTimeoutController(this);

    /** The dedicated background LISTEN/NOTIFY reader (Phase 18). */
    private final BackgroundListener backgroundListener = new BackgroundListener(this);

    CoreConnection(
            WireChannel channel,
            PgConnectionConfig config,
            StartupResult startup,
            HostAndPort connectedHost,
            PgConnectionListener listener) {
        this.channel = channel;
        this.config = config;
        this.startup = startup;
        this.connectedHost = connectedHost;
        this.listener = listener;
        this.capabilities = startup.capabilities();
        this.transactionStatus = startup.transactionStatus();
        this.runtimeParameters = new ConcurrentHashMap<>(startup.parameters());
        this.prepareThreshold = config.prepareThreshold();
        this.effectiveReadTimeout = config.socketTimeout();
        boolean cacheEnabled = config.preparedStatementCacheQueries() > 0
                && config.prepareThreshold() > 0
                && config.queryMode().allowsNamedStatements();
        this.statementCache = cacheEnabled ? new PreparedStatementCache(config.preparedStatementCacheQueries()) : null;
        // Apply application-supplied codecs over the built-ins (C10.11).
        config.codecs().forEach(codecs::register);
    }

    /**
     * Registers an application-supplied {@link Codec} on this connection's registry (C10.11). A
     * codec registered for a built-in OID does not displace the built-in (first registration wins);
     * use it to teach the driver a user-defined type, or register before the built-ins via the
     * config to take precedence.
     */
    public void registerCodec(Codec<?> codec) {
        codecs.register(codec);
    }

    /**
     * Registers a {@link Codec}, <em>overriding</em> any built-in for the same OID or Java type (unlike
     * {@link #registerCodec}, which is first-wins). Intended for the pgjdbc compatibility layer to map
     * built-in types onto their {@code org.postgresql.*} representations at connect time, before any
     * query runs; not part of the general-purpose native API.
     */
    public void registerCodecOverriding(Codec<?> codec) {
        codecs.registerOverriding(codec);
    }

    /**
     * Resolves a user-defined type OID (enum, domain, composite, or an array of one) to a codec by
     * querying the catalog and registering it for reuse (C10.9). Requires the connection to be idle,
     * since it runs catalog queries; call it before decoding rows that contain the type, not
     * mid-stream. The cache is per-database and is invalidated by {@link #reset()}, by a DISCARD, and
     * by a same-connection DROP/ALTER of a TYPE or DOMAIN (A7-F4); call {@link #invalidateTypes()} to
     * force re-resolution after DDL issued out of band.
     */
    public @Nullable Codec<?> resolveType(int oid) {
        requireOpen();
        requireIdle();
        return typeCache.resolve(oid);
    }

    /**
     * Drops every cache-registered user-type codec so the next {@link #resolveType(int)} re-queries
     * the catalog (ADR-0011, A7-F4). Use after DDL the driver cannot observe (a type altered on
     * another connection); same-connection DROP/ALTER TYPE/DOMAIN and DISCARD invalidate automatically.
     */
    public void invalidateTypes() {
        requireOpen();
        requireIdle();
        typeCache.clear();
    }

    /**
     * Runs one or more statements via the simple query protocol and returns a pull-based
     * result stream. The connection is busy until the returned stream is drained or closed
     * (the connection-busy contract, ADR-0005).
     */
    public PgResultStream execute(String sql) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        invalidateCachesForSessionCommand(sql);
        ensureTransactionOpen();
        return sendArmed(disarm -> {
            channel.send(new Query(sql));
            return new SimpleQueryResultStream(this, sql, disarm);
        });
    }

    /**
     * Runs an armed send-and-stream action: claims the connection, arms the query timeout, and hands
     * the disarm hook to {@code action}, which sends the wire messages and builds the stream (whose
     * constructor may prime and fail). The claim is taken before anything can fail, so on any
     * failure the connection is released and the timeout disarmed -- prime() drained to
     * ReadyForQuery (server error) or broke the connection; either way it must not stay busy.
     */
    private PgResultStream sendArmed(Function<Runnable, PgResultStream> action) {
        claimWire();
        Runnable disarm = null;
        try {
            disarm = armQueryTimeout();
            return action.apply(disarm);
        } catch (RuntimeException e) {
            releaseWire();
            if (disarm != null) {
                disarm.run(); // idempotent; covers prime() failures that bypass completeAndRelease
            }
            throw e;
        }
    }

    /**
     * Runs a parameterized statement via the extended query protocol (unnamed statement and
     * portal fast path, ADR-0012) and returns a pull-based result stream. Parameters are encoded
     * by the registered codecs; the connection is busy until the stream is drained or closed.
     */
    public PgResultStream execute(String sql, List<?> parameters) {
        return execute(sql, parameters, config.defaultFetchSize());
    }

    /**
     * Runs a parameterized statement, fetching rows in batches of {@code fetchSize} (0 = all at
     * once) via {@code PortalSuspended} resumption on the unnamed portal (ADR-0005). A positive
     * fetch size keeps result-set memory bounded; it generally requires an open transaction so the
     * portal survives between batches.
     */
    public PgResultStream execute(String sql, List<?> parameters, int fetchSize) {
        if (config.queryMode() == QueryMode.SIMPLE) {
            // SIMPLE mode does not use the extended protocol, so it can neither bind server-side
            // parameters nor open a portal for a bounded fetch; the caller inlines values into the
            // SQL (ADR-0012). A parameterless query runs over the simple protocol; the fetch size is
            // not applicable (the simple protocol returns the whole result).
            if (!parameters.isEmpty()) {
                throw new PgException("query mode SIMPLE does not support server-side parameters: "
                        + "inline values into the SQL, or use the EXTENDED or UNNAMED_ONLY query mode");
            }
            return execute(sql);
        }
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        invalidateCachesForSessionCommand(sql);
        ensureTransactionOpen();
        return statementCache != null
                ? executeCached(sql, parameters, fetchSize)
                : executeUnnamed(sql, parameters, fetchSize);
    }

    /**
     * Whether {@link #pipeline()} works on this connection: true for every query mode that speaks
     * the extended protocol, false only for {@link QueryMode#SIMPLE}, which has no extended-query
     * messages to pipeline. Callers that fall back to a non-pipelined path (e.g. a statement batch
     * under SIMPLE) check this instead of catching the rejection from {@link #pipeline()}.
     */
    @Override
    public boolean supportsPipeline() {
        return config.queryMode() != QueryMode.SIMPLE;
    }

    /**
     * Opens a protocol pipeline (ADR-0019, C11.4/N6.4): queue statements without waiting for
     * results, place explicit Sync error boundaries, read results in queue order. The connection
     * is busy until the pipeline is closed. Requires the extended protocol: the SIMPLE query mode
     * has nothing to pipeline and is rejected. Statements run on the unnamed statement/portal, so
     * every query mode that allows the extended protocol works, including UNNAMED_ONLY.
     */
    @Override
    public PgPipeline pipeline() {
        if (!supportsPipeline()) {
            throw new PgException("query mode SIMPLE does not support pipelining: "
                    + "the simple protocol has no extended-query messages to pipeline (ADR-0019)");
        }
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        claimWire();
        try {
            return new CorePipeline(this);
        } catch (RuntimeException e) {
            releaseWire();
            throw e;
        }
    }

    /** The uniform result formats for statements whose columns are unknown until Describe. */
    int[] unknownColumnFormats() {
        return resultFormatPolicy.forUnknownColumns();
    }

    /** Resolves bind parameters for the write-through path (values encoded straight into the buffer). */
    ParameterEncoder.Deferred encodeDeferred(List<?> parameters) {
        return ParameterEncoder.encodeDeferred(
                parameters, codecs, codecContext(), config.stringType(), lenientComposites);
    }

    /**
     * Write-through resolution over a batch set's parameter array (no per-set list wrapper -- task 6d).
     * Uses the strict composite resolver: {@link #resolveBatchComposites} has already resolved every
     * composite type name while the connection was idle, so a miss here is a hard error rather than a
     * silent literal fallback that would mis-type a row against its resolvable peers.
     */
    ParameterEncoder.Deferred encodeDeferred(Object[] parameters) {
        return ParameterEncoder.encodeDeferred(
                parameters, codecs, codecContext(), config.stringType(), strictComposites);
    }

    /** The single-execute composite resolver: lenient, may run catalog lookups while idle. */
    private final ParameterEncoder.CompositeResolver lenientComposites = new ParameterEncoder.CompositeResolver() {
        @Override
        public @Nullable Codec<?> composite(String typeName) {
            return resolveCompositeLenient(typeName);
        }

        @Override
        public @Nullable Codec<?> compositeArray(String typeName) {
            return resolveCompositeArrayLenient(typeName);
        }
    };

    /** The batch composite resolver: strict, cache-only (see {@link #resolveBatchComposites}). */
    private final ParameterEncoder.CompositeResolver strictComposites = new ParameterEncoder.CompositeResolver() {
        @Override
        public Codec<?> composite(String typeName) {
            return resolveCompositeStrict(typeName);
        }

        @Override
        public Codec<?> compositeArray(String typeName) {
            return resolveCompositeArrayStrict(typeName);
        }
    };

    /**
     * Resolves a composite (row) type by name for a single-execute bind (C10.9), lenient: it runs a
     * catalog lookup while the connection is idle and returns {@code null} when the name does not
     * resolve to a composite, so the encoder falls back to the record literal under the unspecified OID
     * for the server to infer from column or cast context. A single execute is one Bind with one type
     * profile, so this fallback is deterministic for a given statement -- not the cross-row hazard the
     * batch path guards against. Best-effort: any lookup failure yields {@code null} and the same
     * literal/inference fallback.
     */
    private @Nullable Codec<?> resolveCompositeLenient(String typeName) {
        if (isBusy() || !isOpen() || isBroken()) {
            return typeCache.peekComposite(typeName);
        }
        try {
            return typeCache.resolveComposite(typeName);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** The composite-array analogue of {@link #resolveCompositeLenient} (a bound List of composites). */
    private @Nullable Codec<?> resolveCompositeArrayLenient(String typeName) {
        if (isBusy() || !isOpen() || isBroken()) {
            return typeCache.peekCompositeArray(typeName);
        }
        try {
            return typeCache.resolveCompositeArray(typeName);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Resolves a composite (row) type by name for a batch bind (C10.9), strict: cache-only, because the
     * batch pre-resolves every composite type before streaming ({@link #resolveBatchComposites}) and the
     * pipelined send cannot run a catalog query on the busy connection. A miss is a hard error, never a
     * silent literal fallback, so a batch never binds one statement's rows under inconsistent parameter
     * types.
     */
    private Codec<?> resolveCompositeStrict(String typeName) {
        Codec<?> codec = typeCache.peekComposite(typeName);
        if (codec == null) {
            throw new PgException("cannot bind composite parameter: type \"" + typeName
                    + "\" was not resolved before the batch was sent");
        }
        return codec;
    }

    /** The composite-array analogue of {@link #resolveCompositeStrict} (a bound List of composites). */
    private Codec<?> resolveCompositeArrayStrict(String typeName) {
        Codec<?> codec = typeCache.peekCompositeArray(typeName);
        if (codec == null) {
            throw new PgException("cannot bind composite array parameter: array type over \"" + typeName
                    + "\" was not resolved before the batch was sent");
        }
        return codec;
    }

    /**
     * Resolves every composite type name referenced by a batch while the connection is idle, before any
     * Bind is streamed, so the pipelined per-set encode always finds a cached codec (C10.9,
     * {@link #resolveCompositeStrict}). A name that does not resolve to a composite fails here -- before
     * the first send, with the connection still idle and nothing committed -- rather than being silently
     * sent as a record literal under the unspecified OID, which would mis-type the row relative to its
     * resolvable peers. Unlike the single-execute path there is no literal fallback: a batch reuses one
     * parsed statement across every set, so a row that could not declare its composite OID must not bind
     * against it.
     */
    private void resolveBatchComposites(List<Object[]> parameterSets) {
        Set<String> seen = new HashSet<>();
        Set<String> seenArrays = new HashSet<>();
        for (Object[] set : parameterSets) {
            for (Object value : set) {
                if (value instanceof PgComposite composite
                        && seen.add(composite.typeName())
                        && typeCache.resolveComposite(composite.typeName()) == null) {
                    throw new PgException("cannot bind composite parameter: type \"" + composite.typeName()
                            + "\" did not resolve to a composite type on this connection");
                }
                // An array of composites needs both the element and its array type resolved up front.
                if (value instanceof List<?> list
                        && ParameterEncoder.arrayLeafElement(list) instanceof PgComposite element
                        && seenArrays.add(element.typeName())
                        && typeCache.resolveCompositeArray(element.typeName()) == null) {
                    throw new PgException("cannot bind composite array parameter: array type over \""
                            + element.typeName() + "\" did not resolve on this connection");
                }
            }
        }
    }

    /** The unnamed statement/portal fast path: Parse and Bind in one batch, no server-side state. */
    private PgResultStream executeUnnamed(String sql, List<?> parameters, int fetchSize) {
        return executeUnnamed(sql, encodeDeferred(parameters), fetchSize);
    }

    private PgResultStream executeUnnamed(String sql, ParameterEncoder.Deferred encoded, int fetchSize) {
        Parse parse = new Parse("", sql, encoded.typeOids());
        // Unnamed fast path: result columns are not known until Describe, so use the uniform format.
        int[] resultFormats = resultFormatPolicy.forUnknownColumns();
        Bind bind = new Bind("", "", encoded.parameterFormatCodes(), encoded.values(), resultFormats);
        return sendArmed(disarm -> {
            if (fetchSize > 0) {
                // Bounded fetch: Flush (not Sync) so we can resume the portal across Execute batches.
                channel.send(parse, bind, Describe.UNNAMED_PORTAL, new Execute("", fetchSize), Flush.instance());
            } else {
                channel.send(parse, bind, Describe.UNNAMED_PORTAL, Execute.UNNAMED_UNLIMITED, Sync.instance());
            }
            return new ExtendedQueryResultStream(this, fetchSize, disarm);
        });
    }

    /**
     * Promotes a statement to a server-prepared (named) statement once it has been executed
     * {@code prepareThreshold} times, caching it per (SQL, search_path); below the threshold the
     * unnamed fast path is used. Transparently re-prepares on a "cached plan must not change result
     * type" error (SQLSTATE 0A000) after DDL (ADR-0012), and on "prepared statement does not exist"
     * (26000) when the statement vanished server-side in a way the session-command detector cannot
     * see, e.g. a function running DISCARD ALL (N1.21, pgjdbc parity).
     */
    private PgResultStream executeCached(String sql, List<?> parameters, int fetchSize) {
        // Encode once so the declared parameter-type OIDs feed both the cache key (ADR-0012: SQL +
        // parameter types + search_path) and the Parse when this statement is promoted (A7-F1/F2):
        // the same encoded OIDs are declared below and above the threshold, so promotion cannot
        // change the query's parameter typing or result column types.
        ParameterEncoder.Deferred encoded = encodeDeferred(parameters);
        int[] parameterOids = encoded.typeOids();
        String key = cacheKeyMemoized(sql, parameterOids);
        CorePreparedStatement statement = cache().get(key);
        if (statement == null) {
            // Only count uses while un-cached; once promoted, the cache hit above short-circuits and
            // the counter is dropped, so the counter map never accumulates entries for cached SQL.
            if (cache().recordUse(key) < prepareThreshold) {
                return executeUnnamed(sql, encoded, fetchSize);
            }
            statement = cacheNewStatement(key, sql, parameterOids);
        }
        try {
            return executePreparedInternal(statement, encoded, fetchSize);
        } catch (PgException e) {
            // A cached plan invalidated by DDL fails 0A000 ("cached plan must not change result
            // type"), and a statement deallocated behind the driver's back (e.g. a function running
            // DISCARD) fails 26000 ("prepared statement does not exist"): drop it and re-prepare.
            // But only retry the Execute when the transaction is still usable -- inside a now-FAILED
            // transaction the retry fails 25P02 and masks the real cause (A12-M9). There, surface
            // the original error so the caller can roll back.
            String sqlState = e.sqlState();
            boolean retryable = SqlStates.invalidatedPreparedStatement(sqlState);
            if (!retryable || transactionStatus == TransactionStatus.FAILED) {
                throw e;
            }
            cache().remove(key);
            if (SqlStates.CACHED_PLAN_CHANGED.equals(sqlState)) {
                // On 26000 the server-side statement is already gone; only 0A000 leaves one behind.
                deallocate(statement);
            }
            return executePreparedInternal(cacheNewStatement(key, sql, parameterOids), encoded, fetchSize);
        }
    }

    /**
     * The prepared-statement cache key: SQL + search_path + declared parameter-type OIDs (ADR-0012).
     * The OID vector is part of the key so two executions of the same SQL text with different Java
     * parameter types resolve to different server statements instead of binding against a statement
     * parsed for the first type profile (A7-F2).
     */
    private String cacheKey(String sql, int[] parameterOids) {
        StringBuilder key = new StringBuilder(sql.length() + 32);
        key.append(sql)
                .append('\0')
                .append(runtimeParameters.getOrDefault("search_path", ""))
                .append('\0');
        for (int oid : parameterOids) {
            key.append(oid).append(',');
        }
        return key.toString();
    }

    /**
     * {@link #cacheKey} with a single-entry memo (N5.7 P9): repeated executes of the same statement
     * pass the same SQL and OID vector under an unchanged search_path, so the key is rebuilt only
     * when one of those inputs changes. {@code parameterOids} is a fresh array per {@link #encode}
     * and is treated as immutable, so it is stored by reference rather than copied.
     *
     * <p>Package-private as a unit-test seam.
     */
    String cacheKeyMemoized(String sql, int[] parameterOids) {
        String searchPath = runtimeParameters.getOrDefault("search_path", "");
        String memoized = lastCacheKey;
        if (memoized != null
                && sql.equals(lastCacheKeySql)
                && searchPath.equals(lastCacheKeySearchPath)
                && Arrays.equals(parameterOids, lastCacheKeyOids)) {
            return memoized;
        }
        String key = cacheKey(sql, parameterOids);
        lastCacheKeySql = sql;
        lastCacheKeySearchPath = searchPath;
        lastCacheKeyOids = parameterOids;
        lastCacheKey = key;
        return key;
    }

    /**
     * Invalidates the statement and/or type caches before a command that can change what they hold.
     * The statement cache is cleared (with server-side deallocation) before a command that can change
     * {@code search_path} or drop server statements (SET/RESET touching search_path, RESET ALL,
     * DISCARD); the type cache is cleared before a same-connection DROP/ALTER of a TYPE or DOMAIN, or
     * a DISCARD, so a later decode re-resolves the codec (ADR-0011, A7-F4). Runs at submission time
     * while the connection is idle; over-invalidating (e.g. a SET that later fails) only costs a
     * re-resolve, never correctness. Server-side changes the client cannot see (function SET clauses,
     * set_config in queries) are backstopped by the server's own plan revalidation (PostgreSQL 9.3+).
     *
     * <p>Every evicted statement is queued first and the queue flushed <em>once</em>, so clearing the
     * cache costs one round trip rather than one per statement. Calling {@link #deallocate} in the
     * loop instead flushed per name -- the connection is idle here, so nothing coalesced them --
     * which at the default cache size of 256 turned a single {@code SET search_path} into up to 256
     * sequential Close+Sync exchanges.
     */
    void invalidateCachesForSessionCommand(String sql) {
        if (statementCache != null && SessionCommands.invalidatesStatementCache(sql)) {
            for (CorePreparedStatement statement : statementCache.all()) {
                queueDeallocation(statement);
            }
            statementCache.clear();
            flushPendingDeallocations();
        }
        if (SessionCommands.invalidatesTypeCache(sql)) {
            typeCache.clear();
        }
    }

    /** Prepares {@code sql}, caches it under {@code key}, and deallocates any evicted statement. */
    private CorePreparedStatement cacheNewStatement(String key, String sql, int[] parameterOids) {
        CorePreparedStatement prepared = prepare(sql, parameterOids);
        CorePreparedStatement evicted = cache().put(key, prepared);
        if (evicted != null) {
            deallocate(evicted);
        }
        return prepared;
    }

    /**
     * Prepares a named server statement with no declared parameter types, letting the server infer
     * them from the query. Used for explicit prepares (e.g. JDBC {@code PreparedStatement}) whose
     * parameter values are not yet known at Parse time.
     */
    @Override
    public CorePreparedStatement prepare(String sql) {
        return prepare(sql, new int[0]);
    }

    /**
     * Prepares a named server statement (ADR-0012): parses it once with the given declared parameter
     * type OIDs and describes it to capture the resolved parameter OIDs and result column metadata.
     * Declaring the OIDs keeps a promoted statement's parameter typing identical to the unnamed fast
     * path, so query semantics do not change at {@code prepareThreshold} (A7-F1). Reusable via
     * {@link CorePreparedStatement}.
     */
    @Override
    public CorePreparedStatement prepare(String sql, int[] declaredParameterOids) {
        requireOpen();
        requireIdle();
        String name = "pgjava_s" + (++statementCounter);
        claimWire();
        try {
            channel.send(new Parse(name, sql, declaredParameterOids), Describe.statement(name), Sync.instance());
        } catch (RuntimeException e) {
            releaseWire();
            throw e;
        }
        int[] parameterOids = new int[0];
        RowMetadata resultMetadata = SimpleRowMetadata.EMPTY;
        boolean returnsRows = false;
        while (true) {
            BackendMessage message = pullNonAsync();
            switch (message) {
                case ParseComplete ignored -> {
                    /* parsed */
                }
                case ParameterDescription description -> parameterOids = description.parameterTypeOids();
                case RowDescription description -> {
                    resultMetadata = SimpleRowMetadata.of(description);
                    returnsRows = true;
                }
                case NoData ignored -> resultMetadata = SimpleRowMetadata.EMPTY;
                case ErrorResponse error -> throw failSynchronousExchange(error);
                case ReadyForQuery ready -> {
                    onQueryComplete(ready.status());
                    // Compute the Bind result-format vector once here: it is a pure function of the
                    // (now fixed) result column type OIDs and the connection's codec policy, so every
                    // execute of this statement reuses it instead of recomputing two int[] per op.
                    int[] resultFormats = resultFormatPolicy.forColumns(columnTypeOids(resultMetadata), codecs);
                    return new CorePreparedStatement(
                            this, name, sql, parameterOids, resultMetadata, returnsRows, resultFormats);
                }
                default -> throw unexpectedSynchronous(message);
            }
        }
    }

    /** Binds and runs a prepared statement (entry point for an explicit handle), with query timeout. */
    PgResultStream executePrepared(CorePreparedStatement statement, List<?> parameters, int fetchSize) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        return executePreparedInternal(statement, parameters, fetchSize);
    }

    /** Binds and runs a prepared statement without re-parsing it (ADR-0012). No timeout wrapping. */
    private PgResultStream executePreparedInternal(CorePreparedStatement statement, List<?> parameters, int fetchSize) {
        return executePreparedInternal(statement, encodeDeferred(parameters), fetchSize);
    }

    private PgResultStream executePreparedInternal(
            CorePreparedStatement statement, ParameterEncoder.Deferred encoded, int fetchSize) {
        Bind bind = new Bind(
                "", statement.name(), encoded.parameterFormatCodes(), encoded.values(), statement.resultFormatCodes());
        return sendArmed(disarm -> {
            // The statement was already described at prepare time, so skip the portal Describe and send
            // only Bind + Execute + Sync (task 1). The server no longer replies with a RowDescription;
            // the stream is seeded with the statement's execute-time metadata instead.
            if (fetchSize > 0) {
                channel.send(bind, new Execute("", fetchSize), Flush.instance());
            } else {
                channel.send(bind, Execute.UNNAMED_UNLIMITED, Sync.instance());
            }
            return new ExtendedQueryResultStream(
                    this, fetchSize, disarm, statement.executeMetadata(), statement.returnsRows());
        });
    }

    /** The result column type OIDs from described statement metadata, for the binary result policy. */
    private static int[] columnTypeOids(RowMetadata metadata) {
        List<ColumnMetadata> columns = metadata.columns();
        int[] oids = new int[columns.size()];
        for (int i = 0; i < oids.length; i++) {
            oids[i] = columns.get(i).typeOid();
        }
        return oids;
    }

    /** Result-format vector for a statement with no result columns (INSERT/UPDATE/DELETE batches). */
    private static final int[] NO_RESULT_FORMATS = new int[0];

    /**
     * Executes {@code sql} once per parameter set over a pipelined exchange (N5.2). The statement is
     * parsed once as a named statement, then {@code Bind}+{@code Execute} are streamed in windows of
     * up to {@code window} items, each window terminated by a single {@code Sync}, so N executions
     * cost {@code ceil(N/window)} network round-trips instead of N. Returns one update count per
     * parameter set.
     *
     * <p>Intended for row-count batches (INSERT/UPDATE/DELETE without RETURNING); any result rows are
     * discarded. Each window is an implicit transaction: in autocommit each window commits on its
     * Sync, so a failure rolls back only the failing window and the update counts of prior,
     * fully-committed windows are preserved. On failure a {@link PgBatchException} carries those
     * prefix counts and the server error; the connection is drained to ReadyForQuery and left usable.
     * Parameter sets that declare different type-OID profiles (e.g. {@code Integer} then {@code Long}
     * bound to the same column) are split into consecutive runs, each parsed under its own statement
     * with its own declared OIDs (A9-F2), so a uniform batch stays a single Parse while a
     * heterogeneous one still binds every row through a correctly-typed statement.
     *
     * <p>Run statements share the prepared-statement cache (N5.9): once a batch's (SQL, type
     * profile) reaches {@code prepareThreshold} it is promoted to a cached server statement --
     * like pgjdbc's promotion -- and later calls bind it directly, with no Parse and no Close on
     * the wire at all. Below the threshold (or with the cache disabled) each call parses a fresh
     * per-call statement and frees it via a Close piggybacked on the run's last window.
     */
    public long[] executeBatch(String sql, List<Object[]> parameterSets, int window) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        if (parameterSets.isEmpty()) {
            return new long[0];
        }
        return new BatchExecution(sql, parameterSets, Math.max(window, 1)).run();
    }

    /**
     * One {@link #executeBatch} invocation: the per-call state (progress, the carried resolved
     * set, the pipelined exchange) and the run/window/item loops, split into named steps. An inner
     * class so it works directly on the connection's state.
     */
    private final class BatchExecution {

        private final String sql;
        private final List<Object[]> parameterSets;
        private final int windowSize;
        private final int n;
        private final long[] counts;
        private final PipelinedExchange exchange =
                new PipelinedExchange(CoreConnection.this, PipelinedExchange.BATCH_WINDOW_BYTE_BUDGET);
        private final BatchSectionSink sink = new BatchSectionSink();

        /** The next still-unbound, already-resolved set; null once every set is bound. */
        private ParameterEncoder.@Nullable Deferred carried;

        private int done;
        private @Nullable TransactionStatus lastStatus;
        private boolean runEnded;

        BatchExecution(String sql, List<Object[]> parameterSets, int windowSize) {
            this.sql = sql;
            this.parameterSets = parameterSets;
            this.windowSize = windowSize;
            this.n = parameterSets.size();
            this.counts = new long[n];
        }

        long[] run() {
            // Resolve every composite (row) type referenced by the batch up front, while the connection is
            // idle (C10.9): the pipelined per-set encode below runs on a busy connection and cannot issue a
            // catalog query, so a composite must be resolved before streaming or the batch fails cleanly here
            // rather than silently mis-typing a row. No-op for a batch with no composite parameters.
            resolveBatchComposites(parameterSets);
            // Resolve one set at a time, keeping only the current window's parameters live rather than the
            // whole batch (analysis-011 F1): the value bytes are written straight into the outbound buffer
            // as each Bind is appended (write-through, task 10), so a resolved set is dropped as soon as it
            // is bound. Set 0 is resolved before the connection is marked busy, so a homogeneous batch (the
            // common case, where every set resolves the same way) still surfaces a resolution error cleanly
            // before any send. A resolution error on a later, differently-typed set surfaces mid-batch with
            // the committed prefix counts instead -- consistent with a server error in a later window.
            carried = encodeDeferred(parameterSets.get(0));
            // The first run's statement is chosen while the connection is still idle, so a batch whose
            // use count reaches prepareThreshold can promote it into the shared statement cache with a
            // synchronous prepare (N5.9): later calls then bind the cached statement with no Parse and
            // no Close at all, like pgjdbc's promotion. Later runs of a heterogeneous batch cannot
            // prepare mid-pipeline (the connection is busy), but they still reuse cache hits and count
            // uses toward their own promotion by a future call's first run.
            BatchStatement firstRunStatement = batchRunStatement(sql, carried.typeOids(), true);
            Runnable disarm = armQueryTimeout();
            claimWire();
            try {
                while (done < n) {
                    // A run is the maximal span of consecutive sets sharing one declared type-OID profile,
                    // parsed under its own named statement so no row binds through another row's types
                    // (A9-F2). {@code carried} holds the run's first still-unbound, already-resolved set.
                    BatchStatement statement = firstRunStatement != null
                            ? firstRunStatement
                            : batchRunStatement(sql, carried.typeOids(), false);
                    firstRunStatement = null;
                    runOne(statement);
                }
                onQueryComplete(
                        Objects.requireNonNull(lastStatus, "a non-empty batch always completes at least one window"));
                return counts;
            } finally {
                if (disarm != null) {
                    disarm.run();
                }
            }
        }

        /** Streams one run's windows: Parse (unless cached) on the first, Close piggybacked on the last. */
        private void runOne(BatchStatement statement) {
            // A run always starts with a carried set: run() resolves set 0 before the first run,
            // and fillWindow only ends a run by carrying the next set over or exhausting the batch.
            ParameterEncoder.Deferred first =
                    Objects.requireNonNull(carried, "a run always begins with a resolved parameter set");
            int[] profile = first.typeOids();
            String name = statement.name();
            boolean parsed = statement.cached() != null;
            runEnded = false;
            while (!runEnded) {
                exchange.beginWindow();
                if (!parsed) {
                    exchange.append(new Parse(name, sql, profile));
                    parsed = true;
                }
                int chunk = fillWindow(name, profile);
                if (runEnded && statement.cached() == null) {
                    // Piggyback the deallocate on a per-call statement's last window so a successful
                    // run frees it without an extra round trip. A cached statement is never closed
                    // here: the cache owns its lifecycle (N5.9).
                    exchange.append(Close.statement(name));
                }
                exchange.syncAndFlush();
                sink.startWindow(counts, done, chunk);
                PipelinedExchange.Section result = exchange.readSection(sink);
                if (result.error() != null) {
                    failedBatchStatement(statement, result);
                    onQueryComplete(result.status());
                    throw new PgBatchException(result.error(), Arrays.copyOf(counts, done));
                }
                done += chunk;
                lastStatus = result.status();
                // Between windows/runs the connection is ready (Sync returned ReadyForQuery); keep it
                // busy so no other query interleaves, and send the next window immediately.
            }
        }

        /**
         * Appends Bind+Execute per item, encoding its parameters straight into the buffer, then
         * resolves the next set to decide the boundary: a full window (count or byte budget), a
         * changed type profile (a new run, setting {@code runEnded} and carrying the set over), or
         * the end of the batch. Always at least one item, so a single oversized set still makes
         * progress; the budget bounds the whole encoded window (framing included), not just the
         * value bytes. Returns the number of items appended.
         */
        private int fillWindow(String name, int[] profile) {
            int chunk = 0;
            while (true) {
                try {
                    // Write-through (task 10): appending the Bind encodes this set's values
                    // straight into the buffer, so a codec that throws only at encode time
                    // (e.g. an out-of-range or unencodable value) fails here -- before this
                    // window is flushed. The window never ran and the connection sits at
                    // ReadyForQuery from the prior window; release it and report the committed
                    // prefix rather than leaving it busy forever (A12-M11).
                    ParameterEncoder.Deferred set =
                            Objects.requireNonNull(carried, "fillWindow always has a resolved set to bind");
                    exchange.append(new Bind("", name, set.parameterFormatCodes(), set.values(), NO_RESULT_FORMATS));
                } catch (RuntimeException encodeError) {
                    onQueryComplete(lastStatus != null ? lastStatus : transactionStatus);
                    throw batchResolutionFailure(encodeError, counts, done);
                }
                exchange.append(Execute.UNNAMED_UNLIMITED);
                chunk++;
                int nextIndex = done + chunk;
                if (nextIndex >= n) {
                    carried = null;
                    runEnded = true;
                    return chunk;
                }
                ParameterEncoder.Deferred next;
                try {
                    next = encodeDeferred(parameterSets.get(nextIndex));
                } catch (RuntimeException resolveError) {
                    // The current window is not flushed yet, so this set and its window never ran;
                    // the connection sits at ReadyForQuery from the prior window. Release it and
                    // report the committed prefix (mirrors a mid-batch server failure); with nothing
                    // committed the original error surfaces verbatim (the old fail-fast behavior).
                    onQueryComplete(lastStatus != null ? lastStatus : transactionStatus);
                    throw batchResolutionFailure(resolveError, counts, done);
                }
                if (!Arrays.equals(next.typeOids(), profile)) {
                    // Different type profile: this set starts a new run, so end the current run's
                    // last window here and carry the set into the next run.
                    carried = next;
                    runEnded = true;
                    return chunk;
                }
                carried = next;
                if (exchange.windowFull(chunk, windowSize)) {
                    return chunk; // window full; the run continues in the next window (not its last)
                }
            }
        }
    }

    /**
     * Runs a small set of <em>heterogeneous</em> statements -- the multi-row {@code VALUES} batch chunks
     * (N5.9, ADR-0021) -- under a single {@code Sync} section: one implicit transaction, one network round
     * trip, instead of a blocking {@code Sync} per chunk. Each chunk's statement is resolved through the
     * shared prepared-statement cache while the connection is still idle (via {@link #batchRunStatement}
     * with {@code canPrepare} for <em>every</em> chunk, unlike {@link #executeBatch} where only the first
     * run may prepare), so a distinct chunk SQL is Parsed once and reused across every later batch. Every
     * chunk binds a distinct named statement, so no two chunks contend for the unnamed statement.
     *
     * <p>Parameter values encode write-through (task 10): each chunk's values are written straight into the
     * outbound buffer as its {@code Bind} is appended, with no intermediate {@code byte[][]}. The whole
     * (row-free) batch is buffered and flushed once at the terminating {@code Sync} -- as pgjdbc sends a
     * rewritten INSERT batch -- so nothing is flushed and committed piecemeal, and a codec that throws only
     * at encode time fails before any send.
     *
     * <p>All-or-nothing: any chunk's server error -- or a commit-time error at the terminating {@code Sync}
     * (e.g. a {@code DEFERRABLE INITIALLY DEFERRED} constraint) -- rolls the whole batch back; the mapped
     * exception is thrown and the connection is drained to ReadyForQuery and left usable. This matches the
     * array rewrite (a single statement) and pgjdbc (a single-{@code Sync} INSERT batch). Returns the
     * per-chunk affected-row counts on success.
     */
    public long[] executeMultiStatementBatch(List<String> sqls, List<List<?>> parameterSets) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        int chunks = sqls.size();
        long[] counts = new long[chunks];
        if (chunks == 0) {
            return counts;
        }
        // Resolve every chunk up front, while the connection is still idle: this selects each chunk's codecs
        // and declared type OIDs (surfacing a composite/resolution error before any send) and promotes a
        // missing statement into the shared cache with a synchronous prepare (canPrepare=true for every
        // chunk). The value bytes are NOT materialized here -- they encode write-through into the outbound
        // buffer as each Bind is appended below, so no intermediate byte[][] is allocated.
        BatchStatement[] statements = new BatchStatement[chunks];
        ParameterEncoder.Deferred[] resolved = new ParameterEncoder.Deferred[chunks];
        for (int k = 0; k < chunks; k++) {
            ParameterEncoder.Deferred d = encodeDeferred(parameterSets.get(k));
            resolved[k] = d;
            statements[k] = batchRunStatement(sqls.get(k), d.typeOids(), true);
        }
        PipelinedExchange exchange = new PipelinedExchange(this, PipelinedExchange.BATCH_WINDOW_BYTE_BUDGET);
        BatchSectionSink sink = new BatchSectionSink();
        Runnable disarm = armQueryTimeout();
        claimWire();
        try {
            // Stream every chunk into one window terminated by a single Sync: one implicit transaction, one
            // round trip. The whole row-free batch is buffered and flushed once -- the server's tiny replies
            // never fill its send buffer, so even a large single write cannot deadlock, and buffering it all
            // (rather than flushing windows mid-section) keeps the batch atomic.
            exchange.beginWindow();
            for (int k = 0; k < chunks; k++) {
                BatchStatement statement = statements[k];
                String name = statement.name();
                if (statement.cached() == null) {
                    exchange.append(new Parse(name, sqls.get(k), resolved[k].typeOids()));
                }
                try {
                    // Write-through: appending the Bind encodes this chunk's values straight into the buffer,
                    // so a codec that throws only at encode time fails here -- before the window is flushed,
                    // so nothing was sent or committed. Release the connection and rethrow; the caller reports
                    // every element EXECUTE_FAILED (all-or-nothing).
                    exchange.append(new Bind(
                            "", name, resolved[k].parameterFormatCodes(), resolved[k].values(), NO_RESULT_FORMATS));
                } catch (RuntimeException encodeError) {
                    onQueryComplete(transactionStatus);
                    throw encodeError;
                }
                exchange.append(Execute.UNNAMED_UNLIMITED);
                if (statement.cached() == null) {
                    // Free a per-call statement inline; a cached statement is never closed here (the cache
                    // owns its lifecycle). A double-Close (an earlier chunk's Close ran, then failedBatch-
                    // Statement queues it again) is harmless -- Close of a missing statement is a no-op.
                    exchange.append(Close.statement(name));
                }
                if (exchange.sectionTooLarge()) {
                    // The section is atomic, so it cannot be flushed early to make room. Nothing has
                    // been sent: release the connection and say what to do, rather than growing the
                    // buffer until the JVM dies (audit R4).
                    onQueryComplete(transactionStatus);
                    throw new PgException("batch is too large to send as one atomic section: chunk " + (k + 1)
                            + " of " + chunks + " takes it past " + PipelinedExchange.MAX_BUFFERED_SECTION_BYTES
                            + " buffered bytes. Split the batch into smaller executeBatch calls, or reduce the"
                            + " parameter sizes; the whole section must be buffered because it commits or rolls"
                            + " back as a unit (ADR-0021).");
                }
            }
            exchange.syncAndFlush();
            sink.startWindow(counts, 0, chunks);
            PipelinedExchange.Section result = exchange.readSection(sink);
            if (result.error() != null) {
                for (BatchStatement statement : statements) {
                    failedBatchStatement(statement, result);
                }
                onQueryComplete(result.status());
                throw PgExceptions.fromServerMessage(result.error());
            }
            onQueryComplete(result.status());
            return counts;
        } finally {
            if (disarm != null) {
                disarm.run();
            }
        }
    }

    /**
     * Wraps a client-side parameter-resolution failure that surfaced after some batch windows already
     * committed (analysis-011 F1): the caller must still receive the committed prefix counts, so it is
     * reported as a {@link PgBatchException} like a mid-batch server failure. With nothing committed the
     * original error is returned unchanged, preserving the fail-fast behavior for a bad first set.
     */
    private RuntimeException batchResolutionFailure(RuntimeException resolveError, long[] counts, int done) {
        if (done == 0) {
            return resolveError;
        }
        String sqlState = resolveError instanceof PgException pg && pg.sqlState() != null
                ? pg.sqlState()
                : SqlStates.DATA_EXCEPTION;
        return new PgBatchException(
                ServerErrors.client(sqlState, resolveError.getMessage()), Arrays.copyOf(counts, done));
    }

    /**
     * The batch facade's per-window message handler for {@link PipelinedExchange#readSection}:
     * records each item's update count into {@code counts[offset..offset+chunk)}. On error the
     * server skips the remaining items to the Sync, so fewer than {@code chunk} CommandCompletes
     * arrive and the window's items are left uncounted. One sink serves a whole {@code executeBatch}
     * call, re-pointed per window via {@link #startWindow} (no per-row allocation, N5.7).
     */
    private final class BatchSectionSink implements PipelinedExchange.SectionSink {
        // Re-pointed per window by startWindow(); null only between construction and the first.
        private long @Nullable [] counts;
        private int offset;
        private int chunk;
        private int filled;

        void startWindow(long[] counts, int offset, int chunk) {
            this.counts = counts;
            this.offset = offset;
            this.chunk = chunk;
            this.filled = 0;
        }

        @Override
        public @Nullable PgServerMessage onMessage(BackendMessage message, boolean errored) {
            switch (message) {
                case ParseComplete ignored -> {
                    /* statement parsed (first window of the run only) */
                }
                case BindComplete ignored -> {
                    /* one per item */
                }
                case CloseComplete ignored -> {
                    /* the piggybacked deallocate on the last window */
                }
                case RowDescription ignored -> {
                    return errored ? null : batchRowError();
                }
                case NoData ignored -> {
                    /* no Describe was sent; ignore defensively */
                }
                case DataRow ignored -> {
                    return errored ? null : batchRowError();
                }
                case CommandComplete complete -> {
                    long[] target = counts;
                    if (!errored && target != null && filled < chunk) {
                        target[offset + filled] = complete.hasAffectedRows() ? complete.affectedRows() : 0L;
                    }
                    filled++;
                }
                default -> throw unexpectedSynchronous(message);
            }
            return null;
        }
    }

    /**
     * The error recorded when a batch element returns a result set (a RowDescription or DataRow):
     * {@code executeBatch} entries must be row-count statements (JDBC contract), so a batched
     * {@code SELECT ?} or {@code INSERT ... RETURNING} off the generated-keys path fails the batch
     * rather than silently discarding its rows (A9-F1). The first error wins (the sink checks
     * {@code errored} before building one), and the window still drains to ReadyForQuery. The
     * SQLSTATE/message mirror pgjdbc's for drop-in parity.
     */
    private static PgServerMessage batchRowError() {
        return ServerErrors.client("0100E", "A result was returned when none was expected.");
    }

    /**
     * The statement a batch run binds against (N5.9): either a shared-cache entry ({@code cached}
     * non-null, already parsed and never closed by the batch) or a fresh per-call name (parsed
     * inline, Close piggybacked on the run's last window).
     */
    private record BatchStatement(
            String name, @Nullable String key, @Nullable CorePreparedStatement cached) {}

    /**
     * Picks a batch run's statement, mirroring {@link #executeCached}'s promotion policy on the
     * shared statement cache: a hit reuses the server statement with no Parse and no Close; a miss
     * counts a use and, at {@code prepareThreshold}, promotes with a synchronous prepare -- but
     * only for the first run ({@code canPrepare}), which is chosen while the connection is still
     * idle. Later runs of a heterogeneous batch look up and count client-side only (the busy,
     * mid-pipeline connection cannot run the prepare exchange); their profiles promote via a
     * future call's first run. Without a cache (query mode or configuration), every run uses a
     * fresh per-call {@code pgjava_b} name exactly as before.
     */
    private BatchStatement batchRunStatement(String sql, int[] profile, boolean canPrepare) {
        if (statementCache != null) {
            String key = cacheKeyMemoized(sql, profile);
            CorePreparedStatement cached = statementCache.get(key);
            if (cached == null && statementCache.recordUse(key) >= config.prepareThreshold() && canPrepare) {
                cached = cacheNewStatement(key, sql, profile);
            }
            if (cached != null) {
                return new BatchStatement(cached.name(), key, cached);
            }
        }
        return new BatchStatement("pgjava_b" + (++statementCounter), null, null);
    }

    /**
     * Cleans up after a batch window failed on {@code statement} (analysis-011 F3, N5.9). A
     * per-call statement's piggybacked Close never ran (the server discards everything after the
     * error until the Sync), so its name is queued for the deferred-deallocation flush at the next
     * idle boundary -- no extra round trip here, and rollback already freed it when the failure
     * aborted the transaction that parsed it. A cached statement is dropped from the cache (and
     * queued for deallocation) only when the failure says the server-side statement is unusable:
     * 0A000 (cached plan change) or 26000 (statement does not exist), so the next call re-prepares
     * instead of failing forever.
     */
    private void failedBatchStatement(BatchStatement statement, PipelinedExchange.Section result) {
        if (statement.cached() == null) {
            if (result.status() != TransactionStatus.FAILED) {
                pendingDeallocations.add(statement.name());
            }
            return;
        }
        PgServerMessage error =
                Objects.requireNonNull(result.error(), "failedBatchStatement is only called for a failed section");
        if (SqlStates.invalidatedPreparedStatement(error.sqlState())) {
            // Past the early return above the statement is a cache entry, so it has a key.
            cache().remove(Objects.requireNonNull(statement.key(), "a cached batch statement has a cache key"));
            deallocate(statement.cached());
        }
    }

    /**
     * Deallocates a server-prepared statement. If the connection is busy (a result stream is open) or
     * dedicated to a listener, the Close cannot be sent now, so the name is queued and drained the next
     * time the connection returns to idle (analysis-011 F2) rather than leaking until reset/close. A
     * closed connection needs nothing: the server drops every statement when the session ends.
     */
    void deallocate(CorePreparedStatement statement) {
        queueDeallocation(statement);
        flushPendingDeallocations();
    }

    /**
     * Queues one statement for deallocation without flushing, so a caller freeing several (the
     * cache-invalidation sweep) pays one round trip for the batch instead of one each. A closed
     * connection needs nothing: the server drops every statement when the session ends.
     */
    private void queueDeallocation(CorePreparedStatement statement) {
        if (isOpen()) {
            pendingDeallocations.add(statement.name());
        }
    }

    /**
     * Queues a closing pipeline's named statements for deallocation. They cannot be Closed now (the
     * pipeline still holds the connection busy), so like {@link #deallocate} they are drained at the
     * next idle boundary ({@link #requireIdle}), which also runs before the next pipeline -- so the
     * next pipeline's identically-named statements never collide with these. A closed connection
     * needs nothing (the session drops them).
     */
    void deallocatePipelineStatements(List<String> names) {
        if (!isOpen() || names.isEmpty()) {
            return;
        }
        pendingDeallocations.addAll(names);
        flushPendingDeallocations(); // a no-op while the pipeline is busy; the next idle drains them
    }

    /**
     * Sends a Close for every queued deallocation in one Sync-terminated exchange and drains it. A
     * no-op while busy/listening (the queue is drained at the next idle boundary) or when empty; any
     * I/O failure marks the connection broken.
     */
    private void flushPendingDeallocations() {
        if (pendingDeallocations.isEmpty() || isBusy() || backgroundListener.listening() || !isOpen()) {
            return;
        }
        claimWire();
        try {
            channel.beginSend();
            for (String name : pendingDeallocations) {
                channel.append(Close.statement(name));
            }
            channel.append(Sync.instance());
            channel.flush();
        } catch (RuntimeException e) {
            releaseWire();
            throw e;
        }
        pendingDeallocations.clear();
        try {
            onQueryComplete(drainSynchronous());
        } catch (RuntimeException e) {
            markBroken();
        }
    }

    /**
     * The statement cache on a path that only runs when caching is enabled. {@code executeCached},
     * {@code cacheNewStatement} and {@code failedBatchStatement} are each reached only after a
     * {@code statementCache != null} test, so the precondition is asserted here once rather than
     * re-tested at every use.
     */
    private PreparedStatementCache cache() {
        return Objects.requireNonNull(statementCache, "the prepared-statement cache is disabled");
    }

    /** Arms the client-side query timeout; see {@link QueryTimeoutController#arm()}. */
    @Nullable
    Runnable armQueryTimeout() {
        return queryTimeouts.arm();
    }

    /** Reads the next non-async backend message, marking broken on a socket failure. */
    BackendMessage pullNonAsync() {
        while (true) {
            BackendMessage message;
            try {
                message = channel.next();
            } catch (PgException e) {
                markBroken();
                throw e;
            }
            switch (message) {
                case NoticeResponse notice -> onNotice(ServerErrors.toNotice(notice.fields()));
                case ParameterStatus status -> applyParameterStatus(status.name(), status.value());
                case NotificationResponse notification ->
                    onNotification(new PgNotification(
                            notification.processId(), notification.channel(), notification.payload()));
                default -> {
                    return message;
                }
            }
        }
    }

    /** Reads to ReadyForQuery (discarding intervening messages) and returns the transaction status. */
    private TransactionStatus drainSynchronous() {
        while (true) {
            BackendMessage message = pullNonAsync();
            if (message instanceof ReadyForQuery ready) {
                return ready.status();
            }
            if (message instanceof CopyInResponse) {
                channel.send(new CopyFail(PullResultStream.UNEXPECTED_COPY_IN)); // see drainToReadyForQuery
            }
        }
    }

    /** Drains to ReadyForQuery, releases the connection, and maps the server error to an exception. */
    private PgException failSynchronousExchange(ErrorResponse error) {
        PgServerMessage serverMessage = ServerErrors.toServerMessage(error.fields());
        onQueryComplete(drainSynchronous());
        return PgExceptions.fromServerMessage(serverMessage);
    }

    private PgException unexpectedSynchronous(BackendMessage message) {
        markBroken();
        return new PgConnectionException("unexpected message during prepared-statement exchange: "
                + message.getClass().getSimpleName());
    }

    // -- Transaction control (ADR-0012, Phase 13). --

    /** Whether each statement runs in its own transaction (default true). */
    public boolean isAutoCommit() {
        return autoCommit;
    }

    /**
     * Sets autocommit. Turning it off opens transactions lazily (a BEGIN is sent before the next
     * statement); turning it on commits any open transaction first.
     */
    public void setAutoCommit(boolean autoCommit) {
        if (this.autoCommit == autoCommit) {
            return;
        }
        if (autoCommit && transactionStatus != TransactionStatus.IDLE) {
            runCommand("COMMIT");
        }
        this.autoCommit = autoCommit;
    }

    /** Commits the current transaction, if one is open. */
    public void commit() {
        if (transactionStatus != TransactionStatus.IDLE) {
            runCommand("COMMIT");
        }
    }

    /** Rolls back the current transaction, if one is open (also clears a failed-transaction state). */
    public void rollback() {
        if (transactionStatus != TransactionStatus.IDLE) {
            runCommand("ROLLBACK");
        }
    }

    /** Opens an explicit transaction with BEGIN, applying the configured isolation/read-only. */
    public void begin() {
        runCommand(beginCommand());
    }

    /** Builds the BEGIN command with the current isolation level and read-only mode. */
    private String beginCommand() {
        StringBuilder sql = new StringBuilder("BEGIN");
        if (isolationLevel != null) {
            sql.append(" ISOLATION LEVEL ").append(isolationLevel.sql());
        }
        if (readOnly) {
            sql.append(" READ ONLY");
        }
        return sql.toString();
    }

    /**
     * The savepoint auto-management mode in force for this connection (ADR-0012, Phase 13). Fixed at
     * connect time from the {@code autosave} property; exposed so the pgjdbc compat layer can answer
     * {@code PGConnection.getAutosave()} without reaching into the config.
     */
    public Autosave autosave() {
        return config.autosave();
    }

    /** The transaction isolation level applied when a transaction opens, or {@code null} for default. */
    public @Nullable IsolationLevel transactionIsolation() {
        return isolationLevel;
    }

    /** Sets the isolation level applied to subsequently opened transactions. */
    public void setTransactionIsolation(IsolationLevel isolationLevel) {
        this.isolationLevel = isolationLevel;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    /** Sets read-only mode for subsequently opened transactions. */
    public void setReadOnly(boolean readOnly) {
        this.readOnly = readOnly;
    }

    /** Establishes a named savepoint in the current transaction. */
    public void savepoint(String name) {
        runCommand("SAVEPOINT " + quoteIdentifier(name));
    }

    /** Rolls back to a named savepoint. */
    public void rollbackToSavepoint(String name) {
        runCommand("ROLLBACK TO SAVEPOINT " + quoteIdentifier(name));
    }

    /** Releases a named savepoint. */
    public void releaseSavepoint(String name) {
        runCommand("RELEASE SAVEPOINT " + quoteIdentifier(name));
    }

    /**
     * Sets the session {@code search_path} (injection-safe via set_config) and records the value
     * so the prepared-statement cache key (ADR-0012) reflects it: the server does not report
     * {@code search_path} via {@code ParameterStatus}, so the driver tracks it at the points it
     * can observe (this API, and top-level SET/RESET/DISCARD via {@code SessionCommands}).
     */
    public void setSearchPath(@Nullable String searchPath) {
        if (searchPath == null) {
            // Back to whatever the role and database defaults say, which is not a value the client
            // can name -- so it is reset, not set, and the tracked copy is dropped rather than
            // guessed at. The server does not report search_path via ParameterStatus, so nothing
            // else would correct a stale one (see reset()).
            runCommand("SET search_path TO DEFAULT");
            runtimeParameters.remove("search_path");
            return;
        }
        setConfig("search_path", searchPath);
        runtimeParameters.put("search_path", searchPath);
    }

    /** Sets the session {@code application_name} (injection-safe via set_config). */
    public void setApplicationName(String applicationName) {
        setConfig("application_name", applicationName);
    }

    /** Sets a session GUC via set_config; {@code name} is a trusted internal constant, the value binds. */
    // The resource is opened to be closed -- running the statement is the point, the rows are not.
    @SuppressWarnings("try")
    private void setConfig(String name, String value) {
        try (PgResultStream ignored =
                execute("SELECT pg_catalog.set_config('" + name + "', $1, false)", List.of(value))) {
            // value applied for the session
        }
    }

    /**
     * Double-quotes an identifier, doubling any embedded quote. Savepoint names come from the
     * caller, so one that is mixed case, contains a space, or collides with a keyword has to survive
     * as itself -- and must not be able to end the statement and start another.
     */
    private static String quoteIdentifier(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    // -- Reset/validate primitives for external pools (no built-in pool, Phase 15). --

    /**
     * Resets the session for reuse by an external pool: rolls back any open transaction, then runs
     * {@code DISCARD ALL} (clearing plans, temp tables, LISTEN registrations, and session GUCs),
     * and clears the prepared-statement cache since the server has deallocated those statements.
     */
    public void reset() {
        if (transactionStatus != TransactionStatus.IDLE) {
            rollback();
        }
        runCommand("DISCARD ALL");
        if (statementCache != null) {
            statementCache.clear();
        }
        typeCache.clear();
        clearWarnings();
        // DISCARD ALL already dropped every server statement, so any queued deallocations are moot.
        pendingDeallocations.clear();
        // DISCARD ALL reset search_path on the server, but the server does not report it via
        // ParameterStatus, so nothing repopulates our client-tracked copy (set by setSearchPath).
        // Drop it so parameters()/getParameterStatus and the prepared-cache key (cacheKey) do not
        // report a stale pre-reset value; server-reported params keep flowing via ParameterStatus.
        runtimeParameters.remove("search_path");
    }

    // -- Large objects (lo_* fastpath, Phase 19). --

    /** Creates a new large object (read/write) and returns its OID. */
    public long createLargeObject() {
        byte[] result = LargeObjects.required(
                fastpathCall(
                        LargeObjects.LO_CREAT,
                        new byte[][] {LargeObjects.int4(LargeObjects.INV_READ | LargeObjects.INV_WRITE)}),
                "lo_creat");
        return Integer.toUnsignedLong(LargeObjects.toInt4(result));
    }

    /** Opens an existing large object, returning a handle valid within the current transaction. */
    public PgLargeObject openLargeObject(long oid, int mode) {
        byte[] result = LargeObjects.required(
                fastpathCall(
                        LargeObjects.LO_OPEN, new byte[][] {LargeObjects.int4((int) oid), LargeObjects.int4(mode)}),
                "lo_open");
        return new CoreLargeObject(this, LargeObjects.toInt4(result));
    }

    /** Deletes a large object by OID. */
    public void unlinkLargeObject(long oid) {
        fastpathCall(LargeObjects.LO_UNLINK, new byte[][] {LargeObjects.int4((int) oid)});
    }

    /** Invokes a function via the legacy fastpath protocol (binary args and result). */
    byte @Nullable [] fastpathCall(int functionOid, byte[][] arguments) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        beginConversation(new FunctionCall(
                functionOid, new int[] {ProtocolConstants.FORMAT_BINARY}, arguments, ProtocolConstants.FORMAT_BINARY));
        byte[] result = null;
        while (true) {
            BackendMessage message = pullNonAsync();
            switch (message) {
                case FunctionCallResponse response -> result = response.result();
                case ErrorResponse error -> throw failSynchronousExchange(error);
                case ReadyForQuery ready -> {
                    onQueryComplete(ready.status());
                    return result;
                }
                default -> throw unexpectedSynchronous(message);
            }
        }
    }

    // -- COPY (Phase 17). --

    /**
     * Starts a {@code COPY ... TO STDOUT} and returns a stream of raw CopyData chunks (Phase 17).
     * The connection is busy until the returned stream is fully read or closed.
     */
    public PgCopyOutStream copyOut(String sql) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        beginConversation(new Query(sql));
        try {
            return new CoreCopyOutStream(this);
        } catch (RuntimeException e) {
            releaseWire();
            throw e;
        }
    }

    /**
     * Starts a {@code COPY ... FROM STDIN} and returns a stream to write CopyData chunks to
     * (Phase 17). The connection is busy until the copy is finished or aborted.
     */
    public PgCopyInStream copyIn(String sql) {
        requireOpen();
        requireIdle();
        requireUsableTransaction();
        ensureTransactionOpen();
        beginConversation(new Query(sql));
        try {
            return new CoreCopyInStream(this);
        } catch (RuntimeException e) {
            releaseWire();
            throw e;
        }
    }

    /** Liveness check for an external pool: runs {@code SELECT 1}, returning false if it fails. */
    public boolean isValid() {
        if (!isOpen() || isBusy() || backgroundListener.listening()) {
            return false;
        }
        try (PgResultStream stream = execute("SELECT 1")) {
            while (stream.next()) {
                // drain
            }
            return true;
        } catch (PgException e) {
            return false;
        }
    }

    /**
     * Liveness check bounded by {@code timeout}: the {@code SELECT 1} read is capped with a socket
     * read timeout (restored afterward), so a hung check returns false instead of blocking
     * (the {@link PgConnection} contract). A {@code null}/zero timeout adds no bound of its own,
     * but the standing read timeout (network/socket timeout) still applies.
     */
    @Override
    public boolean isValid(Duration timeout) {
        // The listening guard must come before the read-timeout override, which would otherwise
        // stomp the background listener's poll tick.
        if (!isOpen() || isBusy() || backgroundListener.listening()) {
            return false;
        }
        // The probe honors the SMALLER of the validation timeout and the standing read timeout.
        // A zero/null validation timeout must never CLEAR the standing bound -- doing so let a
        // dead link block isValid(0) forever instead of reporting false (found by pgjdbc's
        // ConnectionValidTimeoutTest, which hung the suite on exactly that case).
        channel.transport().setReadTimeout(smallerBound(timeout, effectiveReadTimeout));
        try {
            return isValid();
        } finally {
            channel.transport().setReadTimeout(effectiveReadTimeout);
        }
    }

    /** The tighter of two read bounds, where {@code null}/zero/negative means unbounded. */
    private static @Nullable Duration smallerBound(@Nullable Duration a, @Nullable Duration b) {
        Duration first = a != null && !a.isZero() && !a.isNegative() ? a : null;
        Duration second = b != null && !b.isZero() && !b.isNegative() ? b : null;
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.compareTo(second) <= 0 ? first : second;
    }

    /**
     * Opens a transaction lazily when autocommit is off and none is in progress, and (in
     * {@link Autosave#ALWAYS} mode) establishes an internal savepoint before the statement so a
     * failure can be rolled back to without aborting the whole transaction.
     *
     * <p>No savepoint is installed before the transaction's <em>first</em> statement: there is
     * nothing in the transaction to protect yet, and a preceding {@code SAVEPOINT} would both make
     * {@code SET TRANSACTION ISOLATION LEVEL} non-first and put it in a subtransaction, which the
     * server rejects (pgjdbc #3307; pgjdbc-suite AutoSaveTransactionSettingsTest). A first
     * statement that fails aborts an empty transaction, which {@link #requireUsableTransaction}
     * recovers by rolling back outright.
     */
    private void ensureTransactionOpen() {
        boolean justOpened = false;
        if (!autoCommit && transactionStatus == TransactionStatus.IDLE) {
            runCommand(beginCommand());
            justOpened = true;
        }
        if (config.autosave() == Autosave.ALWAYS
                && transactionStatus == TransactionStatus.IN_TRANSACTION
                && !justOpened) {
            if (autosaveActive) {
                runCommand("RELEASE SAVEPOINT pg_java_autosave");
            }
            runCommand("SAVEPOINT pg_java_autosave");
            autosaveActive = true;
        }
    }

    /**
     * Guards data statements in the aborted-transaction state (C13.2): rolls back to the internal
     * autosave savepoint to recover when {@link Autosave#ALWAYS} is on, otherwise rejects the
     * command until the caller rolls back.
     */
    private void requireUsableTransaction() {
        if (transactionStatus != TransactionStatus.FAILED) {
            return;
        }
        if (config.autosave() == Autosave.ALWAYS) {
            if (autosaveActive) {
                runCommand("ROLLBACK TO SAVEPOINT pg_java_autosave");
                return;
            }
            // The failed statement was the transaction's first (no savepoint is installed before
            // it; see ensureTransactionOpen): the transaction is empty, so recover by rolling it
            // back outright -- ensureTransactionOpen reopens it for the statement about to run.
            runCommand("ROLLBACK");
            return;
        }
        throw new PgException(
                "current transaction is aborted: roll back (or to a savepoint) before issuing further commands");
    }

    /** Runs a transaction/session control command via the simple protocol and updates the status. */
    void runCommand(String sql) {
        requireOpen();
        requireIdle();
        beginConversation(new Query(sql));
        PgServerMessage error = null;
        while (true) {
            BackendMessage message = pullNonAsync();
            switch (message) {
                case CommandComplete ignored -> {
                    /* ok */
                }
                case EmptyQueryResponse ignored -> {
                    /* ok */
                }
                case ErrorResponse failure -> error = ServerErrors.toServerMessage(failure.fields());
                case ReadyForQuery ready -> {
                    onQueryComplete(ready.status());
                    if (error != null) {
                        throw PgExceptions.fromServerMessage(error);
                    }
                    return;
                }
                default -> throw unexpectedSynchronous(message);
            }
        }
    }

    /** Whether a conversation is in flight (a result stream, copy, pipeline or batch is open). */
    private boolean isBusy() {
        return wireOwner.get() != null;
    }

    /**
     * Claims the connection for the calling thread, immediately before the first message of a
     * conversation goes out. This is the guard that actually keeps two threads off one connection:
     * {@link #requireIdle} runs earlier and can only observe an idle state that another thread is
     * about to take. The loser of the race gets this exception rather than a wire whose message
     * sequences are interleaved with another thread's.
     */
    private void claimWire() {
        Thread self = Thread.currentThread();
        Thread other = wireOwner.compareAndExchange(null, self);
        if (other != null) {
            throw new PgException("connection is busy: it is in use by thread " + other.getName()
                    + "; a connection carries one operation at a time (ADR-0005)");
        }
    }

    /** Releases the connection at the end of a conversation, or when one fails to start. */
    private void releaseWire() {
        wireOwner.set(null);
    }

    /**
     * Claims the connection and opens a conversation with its first message, releasing the claim if
     * the send itself fails so the failure surfaces as the I/O error it is rather than as a
     * connection that stays busy forever.
     */
    private void beginConversation(FrontendMessage message) {
        claimWire();
        try {
            channel.send(message);
        } catch (RuntimeException e) {
            releaseWire();
            throw e;
        }
    }

    private void requireIdle() {
        if (backgroundListener.listening()) {
            throw new PgException("connection is dedicated to a background notification listener: "
                    + "call stopListening() or close() before running queries on it");
        }
        if (isBusy()) {
            throw new PgException("connection is busy: drain or close the open result stream before the next query");
        }
        // Idle boundary before the next query: flush any deallocations deferred while a stream was open,
        // so a busy-time statement close is freed before more traffic rather than lingering (F2).
        flushPendingDeallocations();
    }

    private void requireOpen() {
        if (!isOpen()) {
            throw new PgConnectionException("connection is closed");
        }
    }

    /**
     * The effective socket read (SO_TIMEOUT) timeout: {@code config.socketTimeout()} until a JDBC
     * {@code setNetworkTimeout} overrides it. Operations that temporarily change the socket timeout
     * (isValid's bounded check, the NOTIFY listener's poll tick) restore <em>this</em> value, not the
     * immutable config default, so a live {@code setNetworkTimeout} survives them (A7-F6 / N1.12 F6).
     */
    private @Nullable Duration effectiveReadTimeout;

    /**
     * Sets the per-execute query timeout for the next {@code execute}, taking precedence over the
     * connection's configured {@code queryTimeout}; {@code null} clears it. The out-of-band cancel
     * path is otherwise unchanged (JDBC {@code Statement.setQueryTimeout}, N1.2).
     */
    public void setQueryTimeout(Duration timeout) {
        queryTimeouts.override = timeout;
    }

    /**
     * Applies a socket read (SO_TIMEOUT) timeout at runtime for JDBC
     * {@code Connection.setNetworkTimeout}; {@code null}/zero means no timeout.
     */
    public void setNetworkTimeout(Duration timeout) {
        this.effectiveReadTimeout = timeout;
        channel.transport().setReadTimeout(timeout);
    }

    // -- Callbacks used by the result-stream executor (same package). --

    WireChannel channelForExecutor() {
        return channel;
    }

    PgConnectionListener listener() {
        return listener;
    }

    /** The result stream calls this once the query completes (ReadyForQuery): releases the connection. */
    void onQueryComplete(TransactionStatus status) {
        this.transactionStatus = status;
        releaseWire();
        if (status == TransactionStatus.IDLE) {
            // The transaction ended; any autosave savepoint is gone with it.
            this.autosaveActive = false;
        }
        // Back to idle: release the inbound framing buffer if a large row grew it (A7-F7).
        channel.shrinkReadBuffer();
    }

    /** The result stream calls this when the connection failed irrecoverably (socket/protocol). */
    void markBroken() {
        this.broken = true;
        releaseWire();
        LOG.debug("connection marked broken (database={}, user={})", config.database(), config.user());
    }

    /** Routes a server notice to the listener and appends it to the connection warning chain. */
    void onNotice(PgNotice notice) {
        warnings.add(notice);
        warningCount.incrementAndGet();
        // Retained = received - dropped. ConcurrentLinkedQueue.size() walks the chain, so asking it
        // here would put an O(notices) scan on the path this whole area exists to keep O(1).
        while (warningCount.get() - droppedWarnings.get() > MAX_RETAINED_NOTICES) {
            if (warnings.poll() == null) {
                break;
            }
            droppedWarnings.incrementAndGet();
            if (!warnedAboutDroppedNotices) {
                warnedAboutDroppedNotices = true;
                LOG.warn(
                        "more than {} notices accumulated on this connection without being read; dropping the"
                                + " oldest. Read or clear the warning chain (Connection.getWarnings /"
                                + " clearWarnings) if the server raises notices in bulk.",
                        MAX_RETAINED_NOTICES);
            }
        }
        guardedCallback("PgConnectionListener.onNotice", () -> listener.onNotice(notice));
    }

    /**
     * Invokes a user-supplied callback (a {@link PgConnectionListener} method or a notification
     * handler), catching and logging anything it throws (F2): these fire mid-protocol -- inside
     * {@code pullNonAsync}, the result-stream drain, or the background listener's read loop --
     * where an escaping exception would desync the wire or surface as an unexplained broken
     * connection. Callbacks must not throw; when one does, the driver logs it and continues.
     */
    private void guardedCallback(String what, Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException e) {
            LOG.warn("{} threw; continuing (callbacks must not throw)", what, e);
        }
    }

    /** The notices accumulated on this connection since the last {@link #clearWarnings()}. */
    public List<PgNotice> warnings() {
        // ConcurrentLinkedQueue iteration is weakly consistent, so this is safe against a
        // concurrent add by the listener thread with no locking (A12-M17).
        return List.copyOf(warnings);
    }

    @Override
    public int warningCount() {
        // Counted rather than measured: ConcurrentLinkedQueue.size() walks the chain, and this is
        // read once per JDBC execute to mark where a statement's own notices begin (R7).
        return warningCount.get();
    }

    @Override
    public List<PgNotice> warningsSince(int count) {
        // count is an absolute position in the chain, but the retained queue starts at the first
        // notice that was not dropped, so the offset into it is count minus the drop count.
        int skip = Math.max(0, count - droppedWarnings.get());
        List<PgNotice> retained = warnings();
        return skip >= retained.size() ? List.of() : List.copyOf(retained.subList(skip, retained.size()));
    }

    /** Clears the accumulated warning chain. */
    public void clearWarnings() {
        warnings.clear();
        warningCount.set(0);
        droppedWarnings.set(0);
    }

    /** Routes a notification to the event listener and to the background handler or the poll queue. */
    void onNotification(PgNotification notification) {
        guardedCallback("PgConnectionListener.onNotification", () -> listener.onNotification(notification));
        Consumer<PgNotification> handler = notificationHandler;
        if (handler != null) {
            // A throwing handler is logged and the notification dropped (delivery was attempted);
            // it must not desync the wire or kill the connection (F2).
            guardedCallback("notification handler", () -> handler.accept(notification));
        } else {
            notifications.add(notification);
            while (notifications.size() > MAX_RETAINED_NOTIFICATIONS) {
                notifications.poll();
                if (!warnedAboutDroppedNotifications) {
                    warnedAboutDroppedNotifications = true;
                    LOG.warn(
                            "more than {} notifications accumulated on this connection without being read;"
                                    + " dropping the oldest. Drain them (drainNotifications /"
                                    + " pollNotifications) or install a notification handler.",
                            MAX_RETAINED_NOTIFICATIONS);
                }
            }
        }
    }

    // -- LISTEN / NOTIFY delivery (Phase 18). --

    /** Returns and clears the notifications received so far (delivered during query processing). */
    public List<PgNotification> drainNotifications() {
        if (notifications.isEmpty()) {
            return List.of();
        }
        List<PgNotification> drained = List.copyOf(notifications);
        notifications.clear();
        return drained;
    }

    /**
     * Polling delivery (the baseline, ADR design for Phase 18): when idle, issues a minimal
     * round trip so the server flushes any pending notifications, then returns them. Notifications
     * received as a side effect of ordinary queries are already queued; this is for an otherwise
     * idle listening connection.
     */
    public List<PgNotification> pollNotifications() {
        if (!isBusy() && !backgroundListener.listening() && !broken && isOpen()) {
            runCommand("");
        }
        return drainNotifications();
    }

    /**
     * Background delivery: dedicates this connection to listening on a virtual thread that reads
     * notifications and hands each to {@code handler}, until {@link #stopListening()} or
     * {@link #close()}. While the listener runs the connection rejects queries ({@code execute}
     * et al. throw, analysis-004 F10) instead of corrupting the shared wire with concurrent
     * reads. Returns the reader thread; do NOT interrupt it -- interrupting a virtual thread
     * blocked on socket I/O closes the socket. Reads tick on a short read timeout so
     * {@code stopListening()} takes effect without closing the socket.
     *
     * <p>The handler must not throw: an exception it raises is logged and that notification is
     * dropped (delivery was attempted); the listener keeps running (F2).
     */
    public Thread startNotificationListener(Consumer<PgNotification> handler) {
        requireOpen();
        requireIdle();
        notificationHandler = handler;
        // Deliver anything already queued before the handler was installed.
        drainNotifications().forEach(handler);
        return backgroundListener.start();
    }

    /**
     * Stops the background notification listener and returns the connection to idle for normal
     * query use; a no-op when none is running. Blocks until the reader exits (bounded by the
     * listen poll tick).
     */
    public void stopListening() {
        backgroundListener.stop();
    }

    /** Uninstalls the notification handler when the background reader exits. */
    void clearNotificationHandler() {
        notificationHandler = null;
    }

    /** Restores the effective read timeout after an operation that overrode it (A7-F6 / N1.12 F6). */
    void restoreConfiguredReadTimeout() {
        channel.transport().setReadTimeout(effectiveReadTimeout);
    }

    /**
     * Applies a runtime {@code ParameterStatus} report: updates the parameter map and the live
     * session state for the GUCs that affect decoding (client_encoding, TimeZone, DateStyle,
     * standard_conforming_strings, integer_datetimes), then notifies the listener (ADR-0011).
     */
    void applyParameterStatus(String name, String value) {
        runtimeParameters.put(name, value);
        try {
            refreshSessionState(name, value);
        } catch (RuntimeException e) {
            // An unmappable client_encoding, or standard_conforming_strings turned off, throws out of
            // the middle of a response, leaving the rest of it on the wire; reusing the connection
            // would hand this statement's messages to the next one.
            markBroken();
            throw e;
        }
        guardedCallback("PgConnectionListener.onParameterStatus", () -> listener.onParameterStatus(name, value));
    }

    private void refreshSessionState(String name, String value) {
        SessionState s = sessionState;
        if (s == null) {
            return; // still bootstrapping; the initial state is built once bootstrap completes
        }
        this.sessionState = switch (name) {
            case "client_encoding" ->
                new SessionState(
                        s.capabilities(),
                        PgEncodings.toCharset(value),
                        s.integerDatetimes(),
                        s.timeZone(),
                        s.dateStyle(),
                        s.standardConformingStrings());
            case "TimeZone" ->
                new SessionState(
                        s.capabilities(),
                        s.clientEncoding(),
                        s.integerDatetimes(),
                        value,
                        s.dateStyle(),
                        s.standardConformingStrings());
            case "DateStyle" ->
                new SessionState(
                        s.capabilities(),
                        s.clientEncoding(),
                        s.integerDatetimes(),
                        s.timeZone(),
                        value,
                        s.standardConformingStrings());
            case "standard_conforming_strings" -> {
                boolean on = !"off".equalsIgnoreCase(value);
                if (!on && config.forceSessionDefaults()) {
                    // SessionBootstrap refuses "off" at connect time because the SQL lexers assume
                    // standard string literals; a later SET, function or role default reaching the
                    // same state is no safer. The caller's handler marks the connection broken.
                    throw new PgConnectionException("standard_conforming_strings was turned off on this connection;"
                            + " this driver requires it on (the SQL lexer assumes standard string literals), so"
                            + " the connection is closed. Leave it on, or set forceSessionDefaults(false) to"
                            + " relax this.");
                }
                yield new SessionState(
                        s.capabilities(), s.clientEncoding(), s.integerDatetimes(), s.timeZone(), s.dateStyle(), on);
            }
            case "integer_datetimes" ->
                new SessionState(
                        s.capabilities(),
                        s.clientEncoding(),
                        !"off".equalsIgnoreCase(value),
                        s.timeZone(),
                        s.dateStyle(),
                        s.standardConformingStrings());
            default -> s;
        };
    }

    /** Server run-time parameters, updated as {@code ParameterStatus} reports arrive. */
    public Map<String, String> parameters() {
        // Map.copyOf iterates the ConcurrentHashMap weakly-consistently (no CME) to take an immutable
        // snapshot, so a caller cannot race the listener thread's put/refresh (A12-M17).
        return Map.copyOf(runtimeParameters);
    }

    /** The cancellation key (process ID + secret), or {@code null} if none was sent. */
    public @Nullable BackendKeyData backendKeyData() {
        return startup.backendKeyData();
    }

    /** The backend process ID from the server's {@code BackendKeyData}, or 0 if none was sent. */
    public int backendProcessId() {
        BackendKeyData key = startup.backendKeyData();
        return key == null ? 0 : key.processId();
    }

    /**
     * Requests cancellation of the query currently running on this connection (ADR-0004). Sent
     * out-of-band on a fresh side connection, so it is safe to call from another thread while this
     * connection is blocked in a query; the cancelled query then fails with SQLSTATE 57014 on its
     * result stream.
     *
     * <p>A no-op when the connection is idle. A connection-level {@code CancelRequest} carries no
     * query identity, so one sent while nothing is running would be delivered to whatever query
     * starts next and abort it with 57014 -- the {@code MiscTest.singleThreadCancel} failure, where
     * a {@code Statement.cancel()} after each completed query kept cancelling the following one. The
     * {@code busy} check confines a cancel to a query that is actually in flight (pgjdbc likewise
     * skips a cancel unless the statement is executing). It cannot close the window entirely -- the
     * query can finish inside {@link Cancellation#cancel} -- but that residual race is the one the
     * protocol forces, not one we open by cancelling nothing.
     */
    public void cancel() {
        if (!isBusy()) {
            return;
        }
        Cancellation.cancel(connectedHost, config, startup.backendKeyData(), channel.isTls());
    }

    /** The host this connection actually landed on (multi-host failover / load balancing). */
    HostAndPort connectedHost() {
        return connectedHost;
    }

    public Capabilities capabilities() {
        return capabilities;
    }

    /** Runs the post-auth session bootstrap (ADR-0011); called once by the connection assembly. */
    void bootstrapSession() {
        this.sessionState = SessionBootstrap.bootstrap(this, config);
    }

    /** The session state resolved after authentication (encoding, datetimes, time zone). */
    public SessionState sessionState() {
        return Objects.requireNonNull(sessionState, "session state is resolved during connect");
    }

    /** The value-codec registry for this connection (built-ins plus any per-database codecs). */
    public CodecRegistry codecs() {
        return codecs;
    }

    /**
     * A decode context reflecting the live session encoding and integer-datetimes setting. Cached
     * and rebuilt only when the session state changes: {@link SessionState} is an immutable record
     * replaced wholesale on any relevant {@code ParameterStatus}, so an identity check suffices and
     * row/value decoding reuses one instance instead of allocating a context per value access.
     */
    public CodecContext codecContext() {
        SessionState s = sessionState;
        if (s == null) {
            return CodecContext.defaults();
        }
        CodecContext cached = cachedCodecContext;
        if (s != codecContextSource || cached == null) {
            cached = new CodecContext(s.clientEncoding(), s.integerDatetimes(), sessionZone(s));
            cachedCodecContext = cached;
            codecContextSource = s;
        }
        return cached;
    }

    /**
     * The session {@code TimeZone} as a {@link ZoneId}, for rendering binary {@code timestamptz}
     * instants with the session's offset. Falls back to UTC when the server did not report a zone
     * or reported a name Java does not recognize -- the instant is preserved either way; only the
     * displayed offset of a returned {@code OffsetDateTime} would differ from the text form.
     */
    private static ZoneId sessionZone(SessionState s) {
        String tz = s.timeZone();
        if (tz != null) {
            try {
                return ZoneId.of(tz);
            } catch (RuntimeException ignored) {
                // Unrecognized server TimeZone name; UTC keeps the instant correct.
            }
        }
        return ZoneOffset.UTC;
    }

    /** The protocol version negotiated for this connection. */
    public int negotiatedProtocolVersion() {
        return startup.negotiatedProtocolVersion();
    }

    /** The transaction status reported by the first {@code ReadyForQuery}. */
    public TransactionStatus initialTransactionStatus() {
        return startup.transactionStatus();
    }

    /** The current transaction status, updated after each completed query. */
    public TransactionStatus transactionStatus() {
        return transactionStatus;
    }

    /**
     * Whether the connection is currently inside a transaction block (open or failed), i.e. not
     * {@code IDLE}. Exposed as a boolean so callers outside the core module need not depend on the
     * protocol {@link TransactionStatus} enum, keeping the strict {@code jdbc -> core -> protocol}
     * layering (N4.4 / analysis-006 F8).
     */
    public boolean inTransaction() {
        return transactionStatus != TransactionStatus.IDLE;
    }

    /**
     * The current transaction status as its PostgreSQL {@code ReadyForQuery} code: {@code 'I'} (idle),
     * {@code 'T'} (in a transaction block) or {@code 'E'} (in a failed transaction block). Exposed as a
     * {@code char} so callers outside the core module can distinguish the three states without depending
     * on the protocol {@link TransactionStatus} enum (N4.4), keeping the {@code jdbc -> core -> protocol}
     * layering.
     */
    public char transactionStatusCode() {
        return (char) transactionStatus.code();
    }

    /** Whether the connection has broken (socket/protocol failure) and is no longer reusable. */
    public boolean isBroken() {
        // A write failure closes the transport without going through markBroken(); treat a transport
        // that went down while we still believed the connection open as broken so a pool does not
        // reuse it (only a clean close() clears `open`, which is not a break).
        return broken || (open && !channel.isOpen());
    }

    /** Whether this connection is encrypted with TLS. */
    public boolean isTls() {
        return channel.isTls();
    }

    /**
     * The {@code tls-server-end-point} channel-binding value (RFC 5929), or {@code null} when
     * the connection is not over TLS. Consumed by SCRAM-SHA-256-PLUS (Phase 8).
     */
    public byte @Nullable [] channelBindingData() {
        return channel.channelBindingData();
    }

    PgConnectionConfig config() {
        return config;
    }

    WireChannel channel() {
        return channel;
    }

    public boolean isOpen() {
        return open && !broken && channel.isOpen();
    }

    @Override
    public void close() {
        if (!open) {
            return;
        }
        open = false;
        // A graceful Terminate is only possible on a healthy, idle connection. If a result stream
        // is still active (busy) or the connection broke, drop the socket directly: this abandons
        // any in-flight query rather than corrupting the message stream with a mid-result Terminate.
        if (!broken && !isBusy()) {
            try {
                channel.send(Terminate.instance());
            } catch (RuntimeException ignored) {
                // best-effort graceful terminate; close the socket regardless
            }
        }
        channel.close();
        listener.onConnectionClosed();
    }
}
