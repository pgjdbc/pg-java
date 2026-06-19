package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.transport.Transport;
import com.jackdb.pgjava.protocol.ProtocolDecoder;
import com.jackdb.pgjava.protocol.ProtocolEncoder;
import com.jackdb.pgjava.protocol.message.BackendMessage;
import com.jackdb.pgjava.protocol.message.FrontendMessage;

/**
 * The per-connection message pipe: encodes frontend messages onto a {@link Transport}
 * and decodes backend messages from it, driving the blocking read loop (ADR-0001). One
 * channel (and its decoder state) lives for the whole connection, shared by startup and
 * the executor. Single-threaded per use (ADR-0005).
 */
public final class WireChannel implements AutoCloseable {

    private final Transport transport;
    private final ProtocolDecoder decoder;
    private final byte[] readBuffer = new byte[8192];

    public WireChannel(Transport transport, SizeLimits sizeLimits) {
        this.transport = transport;
        this.decoder = sizeLimits.newDecoder();
    }

    /** Encodes and flushes one or more frontend messages in a single write. */
    public void send(FrontendMessage... messages) {
        ProtocolEncoder encoder = new ProtocolEncoder();
        encoder.writeAll(messages);
        transport.write(encoder.toByteArray());
        transport.flush();
    }

    /** Blocks until the next backend message is available, or fails if the server closes. */
    public BackendMessage next() {
        BackendMessage message = decoder.next();
        while (message == null) {
            int n = transport.read(readBuffer, 0, readBuffer.length);
            if (n < 0) {
                throw new PgConnectionException("server closed the connection");
            }
            decoder.feed(readBuffer, 0, n);
            message = decoder.next();
        }
        return message;
    }

    public Transport transport() {
        return transport;
    }

    public boolean isOpen() {
        return transport.isOpen();
    }

    @Override
    public void close() {
        transport.close();
    }
}
