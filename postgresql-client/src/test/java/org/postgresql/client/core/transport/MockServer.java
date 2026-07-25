package org.postgresql.client.core.transport;

import java.io.ByteArrayOutputStream;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.buffer.PgReadBuffer;
import org.postgresql.client.protocol.framing.Frame;
import org.postgresql.client.protocol.framing.FrameReader;

/**
 * A programmable, in-memory mock PostgreSQL server for orchestration unit tests
 * (ADR-0003). It is a {@link Transport} the client talks to directly (no real socket).
 *
 * <p>It splits the client's outbound stream into frames (the first message is the
 * typeless startup/SSL message, the rest are typed) and invokes the registered reactions.
 * A reaction inspects the client {@link Frame} and calls {@link #send(byte[]...)} to queue
 * the bytes the client will read next, which makes multi-round-trip auth flows scriptable.
 */
public final class MockServer implements Transport {

    /** Reacts to one complete client message by sending server responses. */
    @FunctionalInterface
    public interface Reaction {
        void react(MockServer server, Frame clientFrame);
    }

    private final FrameReader clientFrames = new FrameReader();
    private boolean startupPhase = true;
    private Reaction onStartup = (server, frame) -> {};
    private Reaction onMessage = (server, frame) -> {};

    private byte[] toClient = new byte[0];
    private int toClientPosition;
    private final ByteArrayOutputStream fromClient = new ByteArrayOutputStream();
    private boolean open = true;

    /** Sets the reaction for startup-phase client messages (SSLRequest or StartupMessage). */
    public MockServer onStartup(Reaction reaction) {
        this.onStartup = reaction;
        return this;
    }

    /** Sets the reaction for typed client messages after startup. */
    public MockServer onMessage(Reaction reaction) {
        this.onMessage = reaction;
        return this;
    }

    /** Queues bytes for the client to read. */
    public MockServer send(byte[]... messages) {
        int remaining = toClient.length - toClientPosition;
        int extra = 0;
        for (byte[] m : messages) {
            extra += m.length;
        }
        byte[] merged = new byte[remaining + extra];
        System.arraycopy(toClient, toClientPosition, merged, 0, remaining);
        int pos = remaining;
        for (byte[] m : messages) {
            System.arraycopy(m, 0, merged, pos, m.length);
            pos += m.length;
        }
        toClient = merged;
        toClientPosition = 0;
        return this;
    }

    /** All raw bytes the client has written. */
    public byte[] received() {
        return fromClient.toByteArray();
    }

    /** Whether a typeless frame is an SSL or GSS encryption request (vs a StartupMessage). */
    public static boolean isEncryptionRequest(Frame frame) {
        if (frame.typed() || frame.payloadLength() != 4) {
            return false;
        }
        int code = new PgReadBuffer(frame.payload()).readInt();
        return code == ProtocolConstants.SSL_REQUEST_CODE || code == ProtocolConstants.GSSENC_REQUEST_CODE;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
        if (!open) {
            throw new IllegalStateException("mock server transport is closed");
        }
        int available = toClient.length - toClientPosition;
        if (available == 0) {
            return -1;
        }
        int count = Math.min(length, available);
        System.arraycopy(toClient, toClientPosition, buffer, offset, count);
        toClientPosition += count;
        return count;
    }

    @Override
    public void write(byte[] data, int offset, int length) {
        if (!open) {
            throw new IllegalStateException("mock server transport is closed");
        }
        fromClient.write(data, offset, length);
        clientFrames.feed(data, offset, length);
        dispatch();
    }

    private void dispatch() {
        while (true) {
            Frame frame = startupPhase ? clientFrames.nextTypelessFrame() : clientFrames.nextTypedFrame();
            if (frame == null) {
                return;
            }
            if (startupPhase) {
                onStartup.react(this, frame);
                if (!isEncryptionRequest(frame)) {
                    startupPhase = false;
                }
            } else {
                onMessage.react(this, frame);
            }
        }
    }

    @Override
    public void flush() {
        // nothing buffered
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() {
        open = false;
    }
}
