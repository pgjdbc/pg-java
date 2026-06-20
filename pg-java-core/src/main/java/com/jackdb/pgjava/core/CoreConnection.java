package com.jackdb.pgjava.core;

import com.jackdb.pgjava.protocol.message.BackendKeyData;
import com.jackdb.pgjava.protocol.message.Query;
import com.jackdb.pgjava.protocol.message.Terminate;
import com.jackdb.pgjava.protocol.message.TransactionStatus;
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
    private SessionState sessionState;
    private boolean open = true;
    private boolean busy;

    CoreConnection(
            WireChannel channel, PgConnectionConfig config, StartupResult startup, PgConnectionListener listener) {
        this.channel = channel;
        this.config = config;
        this.startup = startup;
        this.listener = listener;
        this.capabilities = startup.capabilities();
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
            return new SimpleQueryResultStream(channel, listener, () -> busy = false);
        } catch (RuntimeException e) {
            // prime() already drained to ReadyForQuery on a server error; the connection is reusable
            busy = false;
            throw e;
        }
    }

    private void requireOpen() {
        if (!isOpen()) {
            throw new PgConnectionException("connection is closed");
        }
    }

    /** Server run-time parameters reported during startup. */
    public Map<String, String> parameters() {
        return startup.parameters();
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

    /** The protocol version negotiated for this connection. */
    public int negotiatedProtocolVersion() {
        return startup.negotiatedProtocolVersion();
    }

    /** The transaction status reported by the first {@code ReadyForQuery}. */
    public TransactionStatus initialTransactionStatus() {
        return startup.transactionStatus();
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
        return open && channel.isOpen();
    }

    @Override
    public void close() {
        if (!open) {
            return;
        }
        open = false;
        try {
            channel.send(Terminate.instance());
        } catch (RuntimeException ignored) {
            // best-effort graceful terminate; close the socket regardless
        }
        channel.close();
        listener.onConnectionClosed();
    }
}
