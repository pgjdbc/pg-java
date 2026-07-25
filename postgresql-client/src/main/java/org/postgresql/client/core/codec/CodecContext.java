package org.postgresql.client.core.codec;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.postgresql.client.core.Experimental;
import org.postgresql.client.core.PgException;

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
@Experimental
public record CodecContext(Charset encoding, boolean integerDatetimes, ZoneId sessionZone) {

    /** A default context: UTF-8 text, integer datetimes, UTC session zone. */
    public static CodecContext defaults() {
        return new CodecContext(StandardCharsets.UTF_8, true, ZoneOffset.UTC);
    }

    /**
     * Decodes server bytes as session-encoding text, failing loudly on bytes the encoding cannot
     * represent instead of substituting U+FFFD (ADR-0011, N1.19). Malformed input typically means
     * the session's claimed encoding does not match the stored bytes -- most often a SQL_ASCII
     * database holding non-ASCII data -- and silently replacing it corrupts on read.
     */
    public String decode(byte[] bytes, int offset, int length) {
        if (encoding == StandardCharsets.ISO_8859_1) {
            // Latin-1 is total: every byte maps to a character, so String's own decode is exact.
            return new String(bytes, offset, length, encoding);
        }
        if (encoding == StandardCharsets.UTF_8 || encoding == StandardCharsets.US_ASCII) {
            // High-bit-free bytes are valid and identical in both, and Latin-1 construction is the
            // cheapest total decode the JDK offers (straight byte copy under compact strings).
            boolean ascii = true;
            for (int i = offset, end = offset + length; i < end; i++) {
                if (bytes[i] < 0) {
                    ascii = false;
                    break;
                }
            }
            if (ascii) {
                return new String(bytes, offset, length, StandardCharsets.ISO_8859_1);
            }
        }
        try {
            // newDecoder() reports malformed/unmappable input rather than replacing it.
            return encoding.newDecoder()
                    .decode(ByteBuffer.wrap(bytes, offset, length))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new PgException(
                    "server sent bytes that are not valid " + encoding.name()
                            + " text; the session encoding does not match the stored data"
                            + " (a SQL_ASCII database holding non-ASCII bytes?)",
                    e);
        }
    }
}
