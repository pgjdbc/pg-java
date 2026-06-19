package com.jackdb.pgjava.protocol.message;

import com.jackdb.pgjava.protocol.buffer.PgReadBuffer;

/**
 * Backend {@code BackendKeyData} ('K'): the process ID and secret key used to issue
 * an out-of-band {@code CancelRequest} for this connection.
 *
 * <p>The secret is decoded as <em>variable length</em> regardless of the negotiated
 * protocol: protocol 3.0 always used a fixed 4-byte secret, while protocol 3.2
 * (PG18+) allows 4..256 bytes. The decoder reads the process ID and preserves the
 * remaining bytes of the payload as the raw secret; the bytes are never reinterpreted
 * (an opaque key from middleware must round-trip unchanged into a later cancel
 * request, ADR-0004).
 */
public record BackendKeyData(int processId, byte[] secretKey) implements BackendMessage {

    public static BackendKeyData decode(PgReadBuffer payload) {
        int processId = payload.readInt();
        byte[] secretKey = payload.readBytes(payload.remaining());
        return new BackendKeyData(processId, secretKey);
    }

    /** Length of the secret key in bytes (4 for protocol 3.0; 4..256 for 3.2). */
    public int secretKeyLength() {
        return secretKey.length;
    }
}
