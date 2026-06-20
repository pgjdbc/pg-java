package com.jackdb.pgjava.core;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Maps PostgreSQL client encoding names to Java {@link Charset}s. The driver forces UTF8 by
 * default (ADR-0011); this covers the common alternatives a caller may opt into and falls back
 * to UTF-8 for an unknown name rather than failing.
 */
final class PgEncodings {

    private PgEncodings() {}

    /** The Java charset for a PostgreSQL {@code client_encoding} name (UTF-8 when unknown/null). */
    static Charset toCharset(String encoding) {
        if (encoding == null) {
            return StandardCharsets.UTF_8;
        }
        return switch (encoding.toUpperCase(Locale.ROOT)) {
            case "UTF8", "UTF-8", "UNICODE" -> StandardCharsets.UTF_8;
            case "SQL_ASCII" -> StandardCharsets.US_ASCII;
            case "LATIN1", "ISO88591" -> StandardCharsets.ISO_8859_1;
            case "LATIN9", "ISO885915" -> tryCharset("ISO-8859-15");
            case "WIN1252" -> tryCharset("windows-1252");
            default -> tryCharset(encoding);
        };
    }

    private static Charset tryCharset(String name) {
        try {
            return Charset.forName(name);
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }
}
