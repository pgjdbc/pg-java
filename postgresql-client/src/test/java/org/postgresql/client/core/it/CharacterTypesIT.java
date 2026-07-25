package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Round-trips the character family (text, varchar, char/bpchar, name, "char") through a real
 * PostgreSQL, covering the padding/truncation rules, multibyte UTF-8, characters that would
 * need escaping in literal SQL, the empty string, and SQL NULL (ADR-0011, ADR-0003).
 */
@Timeout(60)
class CharacterTypesIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    private static String roundTrip(String pgType, String value) {
        try (PgResultStream rs = connection.execute("SELECT $1::" + pgType, Collections.singletonList(value))) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    private static String selectString(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void textAndVarcharRoundTrip() {
        assertEquals("hello world", roundTrip("text", "hello world"));
        assertEquals("hello world", roundTrip("varchar", "hello world"));
        assertEquals("", roundTrip("text", ""), "the empty string is distinct from NULL");
    }

    @Test
    void charPadsAndVarcharTruncatesOnCast() {
        // char(n) is blank-padded to the full width; an explicit varchar(n) cast truncates.
        assertEquals("ab   ", roundTrip("char(5)", "ab"));
        assertEquals("abc", roundTrip("varchar(3)", "abcdef"));
    }

    @Test
    void nameAndSingleByteCharDecode() {
        assertEquals("some_identifier", selectString("SELECT 'some_identifier'::name"));
        // The internal one-byte "char" type keeps only the first character.
        assertEquals("a", selectString("SELECT 'abc'::\"char\""));
    }

    @Test
    void multibyteUtf8RoundTrips() {
        // Built from code points so the source stays ASCII: accented Latin, CJK, and an astral emoji.
        String value = new StringBuilder()
                .append("caf")
                .appendCodePoint(0x00E9) // e-acute
                .append(" ")
                .appendCodePoint(0x4E2D)
                .appendCodePoint(0x6587) // CJK
                .append(" ")
                .appendCodePoint(0x1F600) // astral emoji
                .toString();
        assertEquals(value, roundTrip("text", value));
        // The server agrees on the character (not byte) length.
        try (PgResultStream rs = connection.execute("SELECT length($1::text)", Collections.singletonList(value))) {
            assertTrue(rs.next());
            assertEquals(
                    value.codePointCount(0, value.length()), rs.currentRow().getInt(1));
        }
    }

    @Test
    void charactersNeedingEscapingRoundTripViaParameters() {
        // Binding as a parameter sidesteps literal-SQL quoting entirely.
        String value = "tab\tnewline\nbackslash\\quote'doublequote\"end";
        assertEquals(value, roundTrip("text", value));
    }

    @Test
    void nullTextIsNull() {
        assertNull(roundTrip("text", null));
        assertNull(selectString("SELECT NULL::varchar"));
    }
}
