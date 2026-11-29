package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * PostgreSQL encoding-name mapping (N1.19): known names map, null defaults to UTF-8 (the
 * driver-forced encoding), and an unmappable name fails loudly instead of silently decoding
 * with a guessed charset.
 */
class PgEncodingsTest {

    @Test
    void utf8NamesMapToUtf8() {
        assertEquals(StandardCharsets.UTF_8, PgEncodings.toCharset("UTF8"));
        assertEquals(StandardCharsets.UTF_8, PgEncodings.toCharset("utf-8"));
        assertEquals(StandardCharsets.UTF_8, PgEncodings.toCharset("UNICODE"));
    }

    @Test
    void asciiUnsafeEncodingsAreRefused() {
        for (String name : new String[] {"SJIS", "SHIFT_JIS_2004", "BIG5", "GBK", "UHC", "JOHAB", "GB18030", "sjis"}) {
            assertThrows(PgConfigurationException.class, () -> PgEncodings.toCharset(name), name);
        }
    }

    @Test
    void nullDefaultsToUtf8() {
        assertEquals(StandardCharsets.UTF_8, PgEncodings.toCharset(null));
    }

    @Test
    void sqlAsciiMapsToStrictUsAscii() {
        // US-ASCII + the strict decode makes any high byte a loud failure (N1.19).
        assertEquals(StandardCharsets.US_ASCII, PgEncodings.toCharset("SQL_ASCII"));
    }

    @Test
    void latinNamesMap() {
        assertEquals(StandardCharsets.ISO_8859_1, PgEncodings.toCharset("LATIN1"));
        assertEquals(StandardCharsets.ISO_8859_1, PgEncodings.toCharset("ISO88591"));
        assertEquals(Charset.forName("ISO-8859-15"), PgEncodings.toCharset("LATIN9"));
        assertEquals(Charset.forName("windows-1252"), PgEncodings.toCharset("WIN1252"));
    }

    @Test
    void javaResolvableNamePassesThrough() {
        // The PostgreSQL name EUC_JP is a JDK alias of EUC-JP, so it resolves directly.
        assertEquals(Charset.forName("EUC-JP"), PgEncodings.toCharset("EUC_JP"));
    }

    @Test
    void unknownNameFailsLoudly() {
        PgConfigurationException e =
                assertThrows(PgConfigurationException.class, () -> PgEncodings.toCharset("NOT_A_REAL_ENCODING"));
        assertTrue(e.getMessage().contains("NOT_A_REAL_ENCODING"), e.getMessage());
    }
}
