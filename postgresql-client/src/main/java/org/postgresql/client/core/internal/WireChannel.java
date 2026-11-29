package org.postgresql.client.core.internal;

import java.security.cert.X509Certificate;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.SizeLimits;
import org.postgresql.client.core.transport.TlsTransport;
import org.postgresql.client.core.transport.Transport;
import org.postgresql.client.protocol.ProtocolDecoder;
import org.postgresql.client.protocol.ProtocolEncoder;
import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.message.BackendMessage;
import org.postgresql.client.protocol.message.FrontendMessage;

/**
 * The per-connection message pipe: encodes frontend messages onto a {@link Transport}
 * and decodes backend messages from it, driving the blocking read loop (ADR-0001). One
 * channel (and its decoder state) lives for the whole connection, shared by startup and
 * the executor. Single-threaded per use (ADR-0005).
 */
public final class WireChannel implements AutoCloseable {

    private final Transport transport;
    private final ProtocolDecoder decoder;

    /**
     * The per-connection outbound encoder, reused across sends (reset before each batch) so a
     * connection allocates no encoder or copy per message. Safe because the channel is
     * single-threaded per use (ADR-0005).
     */
    private final ProtocolEncoder encoder = new ProtocolEncoder();

    public WireChannel(Transport transport, SizeLimits sizeLimits) {
        this.transport = transport;
        this.decoder = sizeLimits.newDecoder();
    }

    /** Encodes and flushes one or more frontend messages in a single write. */
    public void send(FrontendMessage... messages) {
        beginSend();
        append(messages);
        flush();
    }

    // Fixed-arity send overloads for the hot paths: the classic Parse/Bind/Describe/Execute/Sync
    // sequence and its subsets are sent per execute, and the varargs form allocates an array each
    // call. These append each message directly, so a steady-state execute allocates no send array.

    /** Encodes and flushes a single frontend message. */
    public void send(FrontendMessage a) {
        beginSend();
        encoder.write(a);
        flush();
    }

    /** Encodes and flushes two frontend messages in a single write. */
    public void send(FrontendMessage a, FrontendMessage b) {
        beginSend();
        encoder.write(a).write(b);
        flush();
    }

    /** Encodes and flushes three frontend messages in a single write. */
    public void send(FrontendMessage a, FrontendMessage b, FrontendMessage c) {
        beginSend();
        encoder.write(a).write(b).write(c);
        flush();
    }

    /** Encodes and flushes four frontend messages in a single write. */
    public void send(FrontendMessage a, FrontendMessage b, FrontendMessage c, FrontendMessage d) {
        beginSend();
        encoder.write(a).write(b).write(c).write(d);
        flush();
    }

    /** Encodes and flushes five frontend messages in a single write. */
    public void send(FrontendMessage a, FrontendMessage b, FrontendMessage c, FrontendMessage d, FrontendMessage e) {
        beginSend();
        encoder.write(a).write(b).write(c).write(d).write(e);
        flush();
    }

    /**
     * Starts a fresh outbound batch, discarding any bytes appended but not yet flushed. Pair with
     * {@link #append} and {@link #flush} to pipeline many messages into bounded writes (N5.2); a
     * plain {@link #send} is {@code beginSend} + {@code append} + {@code flush}.
     */
    public void beginSend() {
        encoder.reset();
    }

    /** Appends frontend messages to the current outbound batch without flushing. */
    public void append(FrontendMessage... messages) {
        encoder.writeAll(messages);
    }

    /** Appends a single frontend message to the current outbound batch without flushing. */
    public void append(FrontendMessage message) {
        encoder.write(message);
    }

    /** The number of bytes buffered in the current outbound batch (since {@link #beginSend}). */
    public int pendingBytes() {
        return encoder.pendingBytes();
    }

    /**
     * Rolls the current outbound batch back to {@code mark} (a prior {@link #pendingBytes()} value
     * taken between messages), dropping only the messages appended after it -- including one left
     * half-encoded by an {@link #append} whose parameter encode threw. Keeps earlier queued
     * messages intact, unlike {@link #beginSend} which discards the whole batch (ADR-0019).
     */
    public void truncatePending(int mark) {
        encoder.truncateTo(mark);
    }

    /**
     * Scrubs the outbound encoder buffer after a sensitive message (an auth secret) has been flushed,
     * so the encoded secret does not linger in the reusable per-connection buffer (ADR-0010, F10).
     */
    public void zeroizeSendBuffer() {
        encoder.zeroize();
    }

    /** Drains the current outbound batch to the transport in a single write-and-flush. */
    public void flush() {
        // The encoder drains the whole batch in one Sink.write call, so writeAndFlush sends and flushes
        // it under a single transport lock (the socket transports override it to skip the extra copy and
        // the second lock).
        encoder.drainTo(transport::writeAndFlush);
    }

    /** Blocks until the next backend message is available, or fails if the server closes. */
    public BackendMessage next() {
        try {
            BackendMessage message = decoder.next();
            while (message == null) {
                // Read straight into the decoder's framing buffer (no staging array + copy): the
                // transport fills the buffer's writable tail directly. Safe because a message is only
                // returned once fully framed, and the caller consumes it before the next read here.
                int n = decoder.fillFrom(transport::read);
                if (n < 0) {
                    throw new PgConnectionException("server closed the connection");
                }
                message = decoder.next();
            }
            return message;
        } catch (ProtocolException e) {
            // A PgConnectionException, so the callers that mark the connection broken on PgException
            // do so for a malformed message too.
            throw new PgConnectionException("protocol violation: " + e.getMessage(), e);
        }
    }

    public Transport transport() {
        return transport;
    }

    /**
     * Releases the inbound framing buffer if a large message grew it, called when the connection
     * returns to idle so one big row does not pin memory for the connection's life (A7-F7).
     */
    public void shrinkReadBuffer() {
        decoder.shrinkIfIdle();
    }

    /** Caps inbound messages at {@code limit} bytes, within the configured maximum, until cleared. */
    public void limitMessageLength(long limit) {
        decoder.limitMessageLength(limit);
    }

    /** Restores the configured maximum inbound message length. */
    public void clearMessageLengthLimit() {
        decoder.clearMessageLengthLimit();
    }

    /** Whether this connection is running over TLS. */
    public boolean isTls() {
        return transport instanceof TlsTransport;
    }

    /**
     * The {@code tls-server-end-point} channel-binding value (RFC 5929) for this connection,
     * or {@code null} when not running over TLS or when the peer presented no certificate.
     * Computed from the server certificate captured during the TLS handshake.
     */
    public byte @Nullable [] channelBindingData() {
        if (transport instanceof TlsTransport tls) {
            X509Certificate peer = tls.peerCertificate();
            if (peer != null) {
                return TlsChannelBinding.tlsServerEndPoint(peer);
            }
        }
        return null;
    }

    public boolean isOpen() {
        return transport.isOpen();
    }

    @Override
    public void close() {
        transport.close();
    }
}
