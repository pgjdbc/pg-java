package org.postgresql.client.core.transport;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * An in-memory {@link Transport} for orchestration unit tests (ADR-0003). Inbound bytes
 * (server-to-client) are pre-scripted with {@link #enqueueInbound(byte[])} and drained by
 * {@link #read}; outbound bytes (client-to-server) are captured for assertions.
 *
 * <p>{@link #maxReadChunk(int)} caps how many bytes a single read returns, which exercises
 * the decoder's handling of fragmented transport reads.
 */
public final class ScriptedTransport implements Transport {

    private byte[] inbound = new byte[0];
    private int inboundPosition;
    private final ByteArrayOutputStream outbound = new ByteArrayOutputStream();
    private boolean open = true;
    private int maxReadChunk = Integer.MAX_VALUE;

    /** Appends bytes the client will read (as if sent by the server). */
    public ScriptedTransport enqueueInbound(byte[] data) {
        int remaining = inbound.length - inboundPosition;
        byte[] merged = new byte[remaining + data.length];
        System.arraycopy(inbound, inboundPosition, merged, 0, remaining);
        System.arraycopy(data, 0, merged, remaining, data.length);
        inbound = merged;
        inboundPosition = 0;
        return this;
    }

    /** Limits the size of a single {@link #read} to simulate fragmented reads. */
    public ScriptedTransport maxReadChunk(int maxReadChunk) {
        this.maxReadChunk = maxReadChunk;
        return this;
    }

    /** All bytes the client has written so far. */
    public byte[] writtenBytes() {
        return outbound.toByteArray();
    }

    /** Discards captured outbound bytes (for asserting on a subsequent exchange). */
    public void clearWritten() {
        outbound.reset();
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
        if (!open) {
            throw new IllegalStateException("transport is closed");
        }
        int available = inbound.length - inboundPosition;
        if (available == 0) {
            return -1; // scripted stream exhausted
        }
        int count = Math.min(Math.min(length, available), maxReadChunk);
        System.arraycopy(inbound, inboundPosition, buffer, offset, count);
        inboundPosition += count;
        return count;
    }

    @Override
    public void write(byte[] data, int offset, int length) {
        if (!open) {
            throw new IllegalStateException("transport is closed");
        }
        outbound.write(data, offset, length);
    }

    @Override
    public void flush() {
        // nothing to flush for an in-memory transport
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    @Override
    public void close() {
        open = false;
    }

    /** Convenience for tests that need a copy of the remaining inbound bytes. */
    public byte[] remainingInbound() {
        return Arrays.copyOfRange(inbound, inboundPosition, inbound.length);
    }
}
