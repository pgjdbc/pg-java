package org.postgresql.client.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;

/**
 * The strict session-encoding decode (N1.19, ADR-0011): bytes the encoding cannot represent
 * raise a PgException instead of silently becoming U+FFFD.
 */
class CodecContextTest {

    private static final CodecContext UTF8 = CodecContext.defaults();

    // Built from code points to keep the source pure ASCII (build gate).
    private static final char E_ACUTE = (char) 0xE9;
    private static final char Y_DIAERESIS = (char) 0xFF;

    private static String decode(CodecContext context, byte[] bytes) {
        return context.decode(bytes, 0, bytes.length);
    }

    @Test
    void asciiDecodes() {
        assertEquals("hello", decode(UTF8, "hello".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void validNonAsciiUtf8Decodes() {
        // "hello" with an accent, then two CJK characters.
        String value = "h" + E_ACUTE + "llo " + (char) 0x4E16 + (char) 0x754C;
        assertEquals(value, decode(UTF8, value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void malformedUtf8FailsLoudly() {
        // 0xC3 opens a two-byte sequence; '(' is not a continuation byte.
        byte[] bytes = {'h', 'i', (byte) 0xC3, '('};
        PgException e = assertThrows(PgException.class, () -> decode(UTF8, bytes));
        assertTrue(e.getMessage().contains("UTF-8"), e.getMessage());
        assertInstanceOf(CharacterCodingException.class, e.getCause());
    }

    @Test
    void truncatedUtf8SequenceFailsLoudly() {
        // The first two bytes of the three-byte euro-sign sequence, cut short.
        byte[] bytes = {(byte) 0xE2, (byte) 0x82};
        assertThrows(PgException.class, () -> decode(UTF8, bytes));
    }

    @Test
    void offsetAndLengthWindowTheSlice() {
        byte[] bytes = "xxabcyy".getBytes(StandardCharsets.US_ASCII);
        assertEquals("abc", UTF8.decode(bytes, 2, 3));
    }

    @Test
    void offsetWindowExcludesMalformedTail() {
        // The malformed byte sits outside the decoded window and must not affect the result.
        byte[] bytes = {'o', 'k', (byte) 0xFF};
        assertEquals("ok", UTF8.decode(bytes, 0, 2));
    }

    @Test
    void latin1DecodesEveryByte() {
        CodecContext latin1 = new CodecContext(StandardCharsets.ISO_8859_1, true, ZoneOffset.UTC);
        byte[] bytes = {'a', (byte) 0xE9, (byte) 0xFF};
        assertEquals("a" + E_ACUTE + Y_DIAERESIS, decode(latin1, bytes));
    }

    @Test
    void usAsciiHighByteFailsLoudly() {
        // The SQL_ASCII mapping: only 7-bit ASCII is defined, so a high byte is a loud error.
        CodecContext ascii = new CodecContext(StandardCharsets.US_ASCII, true, ZoneOffset.UTC);
        assertEquals("plain", decode(ascii, "plain".getBytes(StandardCharsets.US_ASCII)));
        byte[] high = {'a', (byte) 0xE9};
        PgException e = assertThrows(PgException.class, () -> decode(ascii, high));
        assertTrue(e.getMessage().contains("US-ASCII"), e.getMessage());
    }
}
