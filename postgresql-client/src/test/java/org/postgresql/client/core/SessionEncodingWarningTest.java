package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The protocol layer encodes SQL text, identifiers and statement names, and decodes column names
 * and error fields, as UTF-8 whatever the session {@code client_encoding} is (ADR-0011 amendment,
 * audit R10). That is invisible under any ASCII-compatible encoding, so the connect-time warning
 * fires only for the encodings that would actually mangle those strings -- reachable only through
 * {@code forceSessionDefaults(false)}, since the default forces UTF-8.
 */
class SessionEncodingWarningTest {

    @Test
    void asciiCompatibleEncodingsAreSilent() {
        assertNull(warning("UTF8", StandardCharsets.UTF_8));
        assertNull(warning("LATIN1", StandardCharsets.ISO_8859_1));
        assertNull(warning("SQL_ASCII", StandardCharsets.US_ASCII));
        assertNull(warning("WIN1252", Charset.forName("windows-1252")));
        // A multi-byte Asian encoding still leaves the ASCII range alone, which is what matters.
        assertNull(warning("EUC_JP", Charset.forName("EUC-JP")));
        assertNull(warning("SJIS", Charset.forName("Shift_JIS")));
    }

    @Test
    void anEncodingThatDisagreesWithAsciiIsReported() {
        // No PostgreSQL client_encoding maps here today, but PgEncodings resolves an unknown name
        // through Charset.forName, so a JVM charset that re-encodes ASCII can reach the session.
        String message = warning("UTF16", StandardCharsets.UTF_16);
        assertNotNull(message);
        assertTrue(message.contains("UTF16"), message);
        assertTrue(message.contains("UTF-8"), message);
        assertTrue(message.contains("client_encoding"), message);
    }

    private static String warning(String encoding, Charset charset) {
        return SessionBootstrap.nonAsciiEncodingWarning(encoding, charset);
    }
}
