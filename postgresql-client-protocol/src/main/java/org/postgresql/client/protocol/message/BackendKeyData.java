package org.postgresql.client.protocol.message;

import org.postgresql.client.protocol.ProtocolException;
import org.postgresql.client.protocol.buffer.PgReadBuffer;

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
 *
 * <p>The spec's 4..256 range is enforced only at the <em>lower</em> bound: a secret
 * shorter than 4 bytes (including an absent one) is rejected as malformed, since it
 * cannot produce a valid {@code CancelRequest}. The upper bound is intentionally not
 * capped so an opaque middleware key longer than 256 bytes still round-trips unchanged.
 */
public record BackendKeyData(int processId, byte[] secretKey) implements BackendMessage {

    public static BackendKeyData decode(PgReadBuffer payload) {
        int processId = payload.readInt();
        byte[] secretKey = payload.readBytes(payload.remaining());
        if (secretKey.length < 4) {
            throw new ProtocolException("invalid BackendKeyData secret length: " + secretKey.length);
        }
        return new BackendKeyData(processId, secretKey);
    }

    /** Length of the secret key in bytes (4 for protocol 3.0; 4..256 for 3.2). */
    public int secretKeyLength() {
        return secretKey.length;
    }
}
