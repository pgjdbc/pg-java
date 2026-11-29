package org.postgresql.client.core;

import org.postgresql.client.protocol.ProtocolDecoder;
import org.postgresql.client.protocol.framing.FrameReader;

/**
 * Optional, configurable memory caps enforced before a body is read (ADR-0008).
 *
 * <p>{@code maxMessageLength} bounds a whole protocol message (delegated to the frame
 * reader, which checks the length prefix before buffering); it defaults to 1 GiB via
 * {@link #defaults()}. {@code maxSingleValueLength} bounds an individual {@code DataRow}
 * value (enforced before a row is exposed by the pull stream); it defaults to
 * {@link #UNLIMITED} -- applications that want fail-fast on unexpectedly large values
 * opt in.
 *
 * @param maxMessageLength the largest permitted message length, or {@link #UNLIMITED}
 * @param maxSingleValueLength the largest permitted single value length, or {@link #UNLIMITED}
 */
public record SizeLimits(long maxMessageLength, long maxSingleValueLength) {

    /** Sentinel meaning "no limit". */
    public static final long UNLIMITED = 0L;

    private static final SizeLimits UNLIMITED_LIMITS = new SizeLimits(UNLIMITED, UNLIMITED);

    public SizeLimits {
        if (maxMessageLength < 0) {
            throw new IllegalArgumentException("maxMessageLength must be >= 0: " + maxMessageLength);
        }
        if (maxSingleValueLength < 0) {
            throw new IllegalArgumentException("maxSingleValueLength must be >= 0: " + maxSingleValueLength);
        }
    }

    /** No message or value limits; an explicit opt-out of the bounded {@link #defaults()}. */
    public static SizeLimits unlimited() {
        return UNLIMITED_LIMITS;
    }

    /**
     * The safe default: whole messages capped at {@link FrameReader#DEFAULT_MAX_MESSAGE_LENGTH}
     * (about 1 GiB, closing the accumulation-buffer DoS, M2), single values unlimited. Applications that
     * must read even larger messages opt back to {@link #unlimited()} or set a custom cap.
     */
    public static SizeLimits defaults() {
        return new SizeLimits(FrameReader.DEFAULT_MAX_MESSAGE_LENGTH, UNLIMITED);
    }

    public boolean limitsMessages() {
        return maxMessageLength != UNLIMITED;
    }

    public boolean limitsValues() {
        return maxSingleValueLength != UNLIMITED;
    }

    /**
     * Fails fast if {@code valueLength} exceeds {@link #maxSingleValueLength}. Called by the
     * pull stream for each non-null column before a row is exposed; values are zero-copy views
     * of the (message-cap-bounded) frame, so this is a policy check, not an allocation guard.
     */
    public void checkValueLength(long valueLength) {
        if (limitsValues() && valueLength > maxSingleValueLength) {
            throw new PgException(
                    "value length " + valueLength + " exceeds maxSingleValueLength " + maxSingleValueLength);
        }
    }

    /** A protocol decoder configured with this message-length limit. */
    public ProtocolDecoder newDecoder() {
        return new ProtocolDecoder(maxMessageLength);
    }
}
