package com.jackdb.pgjava.core.codec;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * The per-decode context a {@link Codec} needs: the session character set for text-format
 * values, and whether the server uses 64-bit integer datetimes (ADR-0011). Derived from the
 * connection's live {@code SessionState}.
 *
 * @param encoding the client encoding for text values (UTF-8 by default)
 * @param integerDatetimes whether temporal binary formats are integer-based (true on all
 *     supported servers); informational until binary temporal decoding lands
 */
public record CodecContext(Charset encoding, boolean integerDatetimes) {

    /** A default context: UTF-8 text, integer datetimes. */
    public static CodecContext defaults() {
        return new CodecContext(StandardCharsets.UTF_8, true);
    }
}
