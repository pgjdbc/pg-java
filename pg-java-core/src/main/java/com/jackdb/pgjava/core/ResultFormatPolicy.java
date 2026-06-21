package com.jackdb.pgjava.core;

import com.jackdb.pgjava.core.codec.Codec;
import com.jackdb.pgjava.core.codec.CodecRegistry;
import com.jackdb.pgjava.protocol.ProtocolConstants;

/**
 * Chooses the wire format (text or binary) for result columns in a {@code Bind} (ADR-0011,
 * conservative binary policy). The format codes form the {@code Bind} result-format array: an
 * empty array means all text; otherwise one code per column.
 *
 * <p>The built-in codecs currently decode text only (the simple-query path is text, and binary
 * value decoding is a later refinement), so the policy resolves to all-text. The per-column hook
 * consults {@link Codec#preferredFormat()} and activates automatically once binary-capable codecs
 * exist; the unnamed fast path leaves columns unknown at {@code Bind} time and uses the uniform
 * default, while a describe-first path (prepared statements, Phase 12) can use the per-column form.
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
