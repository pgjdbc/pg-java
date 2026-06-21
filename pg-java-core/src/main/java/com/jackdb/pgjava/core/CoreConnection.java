package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.codec.CodecContext;
import com.jackdb.pgjava.core.codec.CodecRegistry;
import com.jackdb.pgjava.core.codec.Codecs;
import com.jackdb.pgjava.protocol.message.BackendKeyData;
import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.Bind;
import com.jackdb.pgjava.protocol.message.Close;
import com.jackdb.pgjava.protocol.message.Describe;
import com.jackdb.pgjava.protocol.message.ErrorResponse;
import com.jackdb.pgjava.protocol.message.Execute;
import com.jackdb.pgjava.protocol.message.Flush;
import com.jackdb.pgjava.protocol.message.NoData;
import com.jackdb.pgjava.protocol.message.NoticeResponse;
import com.jackdb.pgjava.protocol.message.NotificationResponse;
import com.jackdb.pgjava.protocol.message.ParameterDescription;
import com.jackdb.pgjava.protocol.message.ParameterStatus;
import com.jackdb.pgjava.protocol.message.Parse;
import com.jackdb.pgjava.protocol.message.ParseComplete;
import com.jackdb.pgjava.protocol.message.Query;
import com.jackdb.pgjava.protocol.message.ReadyForQuery;
import com.jackdb.pgjava.protocol.message.RowDescription;
import com.jackdb.pgjava.protocol.message.Sync;
import com.jackdb.pgjava.protocol.message.Terminate;
import com.jackdb.pgjava.protocol.message.TransactionStatus;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A live, post-startup PostgreSQL connection: the established session over a
 * {@link WireChannel}. This minimal form (C6.2) exposes the negotiated session state and
 * lifecycle; the simple-query executor and the full {@link PgConnection} surface are
 * layered on in C6.3 and later.
 *
 * <p>Single-threaded per use; not shared across threads (ADR-0005).
 */
public final class CoreConnection implements AutoCloseable {

    private final WireChannel channel;
    private final PgConnectionConfig config;
    private final StartupResult startup;
    private final PgConnectionListener listener;
    private final Capabilities capabilities;
    private final Map<String, String> runtimeParameters;
    private final CodecRegistry codecs = Codecs.defaultRegistry();
    private final ResultFormatPolicy resultFormatPolicy = ResultFormatPolicy.TEXT;
    private SessionState sessionState;
    private TransactionStatus transactionStatus;
    private boolean open = true;
    private boolean busy;
    private boolean broken;
    private int statementCounter;

    CoreConnection(
            WireChannel channel, PgConnectionConfig config, StartupResult startup, PgConnectionListener listener) {
        this.channel = channel;
        this.config = config;
        this.startup = startup;
        this.listener = listener;
        this.capabilities = startup.capabilities();
        this.transactionStatus = startup.transactionStatus();
        this.runtimeParameters = new LinkedHashMap<>(startup.parameters());
    }

    /**
     * Runs one or more statements via the simple query protocol and returns a pull-based
     * result stream. The connection is busy until the returned stream is drained or closed
     * (the connection-busy contract, ADR-0005).
     */
    public PgResultStream execute(String sql) {
        requireOpen();
        if (busy) {
            throw new PgException("connection is busy: drain or close the open result stream before the next query");
        }
        channel.send(new Query(sql));
        busy = true;
        try {
            return new SimpleQueryResultStream(this, sql);
        } catch (RuntimeException e) {
            // prime() drained to ReadyForQuery (server error) or broke the connection; either way unbusy it
            busy = false;
            throw e;
        }
    }

    /**
     * Runs a parameterized statement via the extended query protocol (unnamed statement and
     * portal fast path, ADR-0012) and returns a pull-based result stream. Parameters are encoded
     * by the registered codecs; the connection is busy until the stream is drained or closed.
     */
    public PgResultStream execute(String sql, List<Object> parameters) {
        return execute(sql, parameters, config.defaultFetchSize());
    }

    /**
     * Runs a parameterized statement, fetching rows in batches of {@code fetchSize} (0 = all at
     * once) via {@code PortalSuspended} resumption on the unnamed portal (ADR-0005). A positive
     * fetch size keeps result-set memory bounded; it generally requires an open transaction so the
     * portal survives between batches.
     */
    public PgResultStream execute(String sql, List<Object> parameters, int fetchSize) {
        requireOpen();
        if (busy) {
            throw new PgException("connection is busy: drain or close the open result stream before the next query");
        }
        ParameterEncoder.Encoded encoded =
                ParameterEncoder.encode(parameters, codecs, codecContext(), config.stringType());
        Parse parse = new Parse("", sql, encoded.typeOids());
        // Unnamed fast path: result columns are not known until Describe, so use the uniform format.
        int[] resultFormats = resultFormatPolicy.forUnknownColumns();
        Bind bind = new Bind("", "", encoded.parameterFormatCodes(), encoded.values(), resultFormats);
        if (fetchSize > 0) {
            // Bounded fetch: Flush (not Sync) so we can resume the portal across Execute batches.
            channel.send(parse, bind, Describe.portal(""), new Execute("", fetchSize), Flush.instance());
        } else {
            channel.send(parse, bind, Describe.portal(""), Execute.unlimited(""), Sync.instance());
        }
        busy = true;
        try {
            return new ExtendedQueryResultStream(this, fetchSize);
        } catch (RuntimeException e) {
            busy = false;
            throw e;
        }
    }

    /**
     * Prepares a named server statement (ADR-0012): parses it once and describes it to capture the
     * parameter type OIDs and result column metadata. Reusable via {@link CorePreparedStatement}.
     */
    public CorePreparedStatement prepare(String sql) {
        requireOpen();
        requireIdle();
        String name = "pgjava_s" + (++statementCounter);
        channel.send(new Parse(name, sql, new int[0]), Describe.statement(name), Sync.instance());
        busy = true;
        int[] parameterOids = new int[0];
        RowMetadata resultMetadata = SimpleRowMetadata.EMPTY;
        while (true) {
            BackendMessage message = pullNonAsync();
            switch (message) {
                case ParseComplete ignored -> { /* parsed */ }
                case ParameterDescription description -> parameterOids = description.parameterTypeOids();
                case RowDescription description -> resultMetadata = SimpleRowMetadata.of(description);
                case NoData ignored -> resultMetadata = SimpleRowMetadata.EMPTY;
                case ErrorResponse error -> throw failSynchronousExchange(error);
                case ReadyForQuery ready -> {
                    onQueryComplete(ready.status());
                    return new CorePreparedStatement(this, name, sql, parameterOids, resultMetadata);
                }
                default -> throw unexpectedSynchronous(message);
            }
        }
    }

    /** Binds and runs a prepared statement without re-parsing it (ADR-0012). */
    PgResultStream executePrepared(CorePreparedStatement statement, List<Object> parameters, int fetchSize) {
        requireOpen();
        requireIdle();
        ParameterEncoder.Encoded encoded =
                ParameterEncoder.encode(parameters, codecs, codecContext(), config.stringType());
        Bind bind = new Bind(
                "", statement.name(), encoded.parameterFormatCodes(), encoded.values(),
                resultFormatPolicy.forUnknownColumns());
        if (fetchSize > 0) {
            channel.send(bind, Describe.portal(""), new Execute("", fetchSize), Flush.instance());
        } else {
            channel.send(bind, Describe.portal(""), Execute.unlimited(""), Sync.instance());
        }
        busy = true;
        try {
            return new ExtendedQueryResultStream(this, fetchSize);
        } catch (RuntimeException e) {
            busy = false;
            throw e;
        }
    }

    /** Deallocates a server-prepared statement; best-effort if the connection is busy or broken. */
    void deallocate(CorePreparedStatement statement) {
        if (!isOpen() || busy) {
            return;
        }
        channel.send(Close.statement(statement.name()), Sync.instance());
        busy = true;
        try {
            onQueryComplete(drainSynchronous());
        } catch (RuntimeException e) {
            markBroken();
        }
    }

    /** Reads the next non-async backend message, marking broken on a socket failure. */
    private BackendMessage pullNonAsync() {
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
            if (pullNonAsync() instanceof ReadyForQuery ready) {
                return ready.status();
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
        return new PgConnectionException(
                "unexpected message during prepared-statement exchange: " + message.getClass().getSimpleName());
    }

    private void requireIdle() {
        if (busy) {
            throw new PgException("connection is busy: drain or close the open result stream before the next query");
        }
    }

    private void requireOpen() {
        if (!isOpen()) {
            throw new PgConnectionException("connection is closed");
        }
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
        this.busy = false;
    }

    /** The result stream calls this when the connection failed irrecoverably (socket/protocol). */
    void markBroken() {
        this.broken = true;
        this.busy = false;
    }

    /** Routes a server notice to the listener (async-message channel; never throws). */
    void onNotice(PgNotice notice) {
        listener.onNotice(notice);
    }

    /** Routes a LISTEN/NOTIFY notification to the listener. */
    void onNotification(PgNotification notification) {
        listener.onNotification(notification);
    }

    /**
     * Applies a runtime {@code ParameterStatus} report: updates the parameter map and the live
     * session state for the GUCs that affect decoding (client_encoding, TimeZone, DateStyle,
     * standard_conforming_strings, integer_datetimes), then notifies the listener (ADR-0011).
     */
    void applyParameterStatus(String name, String value) {
        runtimeParameters.put(name, value);
        refreshSessionState(name, value);
        listener.onParameterStatus(name, value);
    }

    private void refreshSessionState(String name, String value) {
        SessionState s = sessionState;
        if (s == null) {
            return; // still bootstrapping; the initial state is built once bootstrap completes
        }
        this.sessionState = switch (name) {
            case "client_encoding" -> new SessionState(
                    s.capabilities(), PgEncodings.toCharset(value), s.integerDatetimes(), s.timeZone(),
                    s.dateStyle(), s.standardConformingStrings());
            case "TimeZone" -> new SessionState(
                    s.capabilities(), s.clientEncoding(), s.integerDatetimes(), value,
                    s.dateStyle(), s.standardConformingStrings());
            case "DateStyle" -> new SessionState(
                    s.capabilities(), s.clientEncoding(), s.integerDatetimes(), s.timeZone(),
                    value, s.standardConformingStrings());
            case "standard_conforming_strings" -> new SessionState(
                    s.capabilities(), s.clientEncoding(), s.integerDatetimes(), s.timeZone(),
                    s.dateStyle(), !"off".equalsIgnoreCase(value));
            case "integer_datetimes" -> new SessionState(
                    s.capabilities(), s.clientEncoding(), !"off".equalsIgnoreCase(value), s.timeZone(),
                    s.dateStyle(), s.standardConformingStrings());
            default -> s;
        };
    }

    /** Server run-time parameters, updated as {@code ParameterStatus} reports arrive. */
    public Map<String, String> parameters() {
        return Collections.unmodifiableMap(runtimeParameters);
    }

    /** The cancellation key (process ID + secret), or {@code null} if none was sent. */
    public BackendKeyData backendKeyData() {
        return startup.backendKeyData();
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
        return sessionState;
    }

    /** The value-codec registry for this connection (built-ins plus any per-database codecs). */
    public CodecRegistry codecs() {
        return codecs;
    }

    /** A decode context reflecting the live session encoding and integer-datetimes setting. */
    public CodecContext codecContext() {
        SessionState s = sessionState;
        return s == null ? CodecContext.defaults() : new CodecContext(s.clientEncoding(), s.integerDatetimes());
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

    /** Whether the connection has broken (socket/protocol failure) and is no longer reusable. */
    public boolean isBroken() {
        return broken;
    }

    /** Whether this connection is encrypted with TLS. */
    public boolean isTls() {
        return channel.isTls();
    }

    /**
     * The {@code tls-server-end-point} channel-binding value (RFC 5929), or {@code null} when
     * the connection is not over TLS. Consumed by SCRAM-SHA-256-PLUS (Phase 8).
     */
    public byte[] channelBindingData() {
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
        // A broken connection cannot exchange a graceful Terminate; just drop the socket.
        if (!broken) {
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
