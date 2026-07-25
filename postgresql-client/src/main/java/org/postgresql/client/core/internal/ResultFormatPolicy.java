package org.postgresql.client.core.internal;

import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.protocol.ProtocolConstants;

/**
 * Chooses the wire format (text or binary) for result columns in a {@code Bind} (ADR-0011,
 * conservative binary policy). The format codes form the {@code Bind} result-format array: an
 * empty array means all text; otherwise one code per column.
 *
 * <p>Stable built-in scalar codecs (int2/int4/int8/oid/float4/float8/bool/bytea) declare
 * {@link Codec#preferredFormat()} == binary, so {@link #forColumns} emits per-column binary for
 * them and stays compact all-text otherwise. The named/prepared path describes the statement first,
 * so the result column OIDs are known at {@code Bind} time and it uses the per-column form; the
 * unnamed fast path leaves columns unknown at {@code Bind} time and uses the uniform text default.
 */
public final class ResultFormatPolicy {

    private static final int[] ALL_TEXT = new int[0];

    /** The default policy: all result columns in text format. */
    public static final ResultFormatPolicy TEXT = new ResultFormatPolicy();

    private ResultFormatPolicy() {}

    /** Result-format codes for a {@code Bind} when the result columns are not yet known. */
    public int[] forUnknownColumns() {
        return ALL_TEXT;
    }

    /**
     * Per-column result-format codes for known result column type OIDs, choosing each column's
     * codec preferred format. Returns an empty array (all text) when no column would use binary,
     * keeping the common case compact.
     */
    public int[] forColumns(int[] columnTypeOids, CodecRegistry registry) {
        int[] formats = new int[columnTypeOids.length];
        boolean anyBinary = false;
        for (int i = 0; i < columnTypeOids.length; i++) {
            Codec<?> codec = registry.forOid(columnTypeOids[i]);
            int format = codec != null ? codec.preferredFormat() : ProtocolConstants.FORMAT_TEXT;
            formats[i] = format;
            anyBinary |= format == ProtocolConstants.FORMAT_BINARY;
        }
        return anyBinary ? formats : ALL_TEXT;
    }
}
