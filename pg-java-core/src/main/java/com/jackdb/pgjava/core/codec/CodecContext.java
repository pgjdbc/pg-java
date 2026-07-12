package com.jackdb.pgjava.core.codec;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * The per-decode context a {@link Codec} needs: the session character set for text-format
 * values, whether the server uses 64-bit integer datetimes (ADR-0011), and the session time
 * zone. Derived from the connection's live {@code SessionState}.
 *
 * <p>The {@code sessionZone} reconstructs the offset the server prints for a {@code timestamptz}:
 * the binary form is an offset-less UTC instant, so the binary decoder renders it in this zone to
 * match the session-timezone offset of the text form.
 *
 * @param encoding the client encoding for text values (UTF-8 by default)
 * @param integerDatetimes whether temporal binary formats are integer-based (true on all
 *     supported servers)
 * @param sessionZone the session time zone, used to render binary {@code timestamptz} instants
 *     with the session's offset (UTC by default)
 */
public record CodecContext(Charset encoding, boolean integerDatetimes, ZoneId sessionZone) {

    /** A default context: UTF-8 text, integer datetimes, UTC session zone. */
    public static CodecContext defaults() {
        return new CodecContext(StandardCharsets.UTF_8, true, ZoneOffset.UTC);
    }
}
