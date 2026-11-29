package org.postgresql.client.core;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Maps PostgreSQL client encoding names to Java {@link Charset}s. The driver forces UTF8 by
 * default (ADR-0011); this covers the common alternatives a caller may opt into. A name that
 * maps to no Java charset fails loudly (N1.19): decoding with a guessed charset silently
 * corrupts data, which is strictly worse than refusing.
 */
final class PgEncodings {

    private PgEncodings() {}

    /**
     * The Java charset for a PostgreSQL {@code client_encoding} name (UTF-8 when null, i.e. the
     * server never reported one).
     *
     * @throws PgConfigurationException when the name maps to no charset in this JVM
     */
    static Charset toCharset(@Nullable String encoding) {
        if (encoding == null) {
            return StandardCharsets.UTF_8;
        }
        return switch (encoding.toUpperCase(Locale.ROOT)) {
            case "UTF8", "UTF-8", "UNICODE" -> StandardCharsets.UTF_8;
            // SQL_ASCII means "no encoding": only 7-bit ASCII is defined. Mapping to US_ASCII
            // makes any high byte a loud decode failure instead of silent mojibake (N1.19).
            case "SQL_ASCII" -> StandardCharsets.US_ASCII;
            case "LATIN1", "ISO88591" -> StandardCharsets.ISO_8859_1;
            case "LATIN9", "ISO885915" -> requireCharset(encoding, "ISO-8859-15");
            case "WIN1252" -> requireCharset(encoding, "windows-1252");
            // SQL text always goes out as UTF-8. Read in one of these, a UTF-8 byte can become a
            // lead byte that takes the next ASCII byte as its trail, so a backslash or quote in a
            // literal disappears and the rest of the literal runs as SQL.
            case "SJIS", "SHIFT_JIS_2004", "BIG5", "GBK", "UHC", "JOHAB", "GB18030" ->
                throw new PgConfigurationException("client_encoding '" + encoding + "' is not supported: it can"
                        + " read an ASCII byte as part of a multibyte character. Use client_encoding=UTF8.");
            default -> requireCharset(encoding, encoding);
        };
    }

    private static Charset requireCharset(String encoding, String name) {
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            throw new PgConfigurationException(
                    "client_encoding '" + encoding + "' maps to no charset in this JVM; the driver"
                            + " cannot decode text it cannot represent. Use client_encoding=UTF8"
                            + " (the driver default) or an encoding this JVM supports.",
                    e);
        }
    }
}
