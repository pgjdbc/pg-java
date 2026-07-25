package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises common PostgreSQL string functions and operators against a real server, decoding
 * each scalar result as text, int, or bool from column 1 (ADR-0003). A single connection is
 * shared across the class to keep the suite fast.
 */
@Timeout(60)
class StringFunctionsIT extends AbstractPostgresIT {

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

    /** Runs {@code sql} and decodes column 1 as text. */
    private static String str(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    /** Runs {@code sql} and decodes column 1 as an int. */
    private static int intval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    /** Runs {@code sql} and decodes column 1 as a bool. */
    private static boolean boolval(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getBoolean(1);
        }
    }

    @Test
    void concatAndOperator() {
        assertEquals("foobar", str("SELECT 'foo' || 'bar'"));
        assertEquals("a1t", str("SELECT concat('a', 1, true)"));
    }

    @Test
    void upperLowerInitcap() {
        assertEquals("ABC", str("SELECT upper('abc')"));
        assertEquals("abc", str("SELECT lower('ABC')"));
        assertEquals("Hello World", str("SELECT initcap('hello world')"));
    }

    @Test
    void lengthAndCharLength() {
        assertEquals(5, intval("SELECT length('hello')"));
        assertEquals(5, intval("SELECT char_length('hello')"));
    }

    @Test
    void substringAndPosition() {
        assertEquals("bcd", str("SELECT substring('abcdef' from 2 for 3)"));
        assertEquals(3, intval("SELECT position('cd' in 'abcdef')"));
    }

    @Test
    void trimVariants() {
        assertEquals("x", str("SELECT trim(' x ')"));
        assertEquals("abc", str("SELECT ltrim('xxabc', 'x')"));
        assertEquals("abc", str("SELECT rtrim('abcxx', 'x')"));
    }

    @Test
    void replaceAndSplitPart() {
        assertEquals("a_b_c", str("SELECT replace('a-b-c', '-', '_')"));
        assertEquals("b", str("SELECT split_part('a,b,c', ',', 2)"));
    }

    @Test
    void regexpReplaceAndMatch() {
        assertEquals("foo#bar", str("SELECT regexp_replace('foo123bar', '[0-9]+', '#')"));
        assertTrue(boolval("SELECT 'abc123' ~ '^[a-z]+[0-9]+$'"));
    }

    @Test
    void lpadRpadRepeat() {
        assertEquals("007", str("SELECT lpad('7', 3, '0')"));
        assertEquals("700", str("SELECT rpad('7', 3, '0')"));
        assertEquals("ababab", str("SELECT repeat('ab', 3)"));
    }

    @Test
    void formatFunction() {
        assertEquals("k=42", str("SELECT format('%s=%s', 'k', 42)"));
    }

    @Test
    void caseInsensitiveLike() {
        assertTrue(boolval("SELECT 'Hello' ILIKE 'hello'"));
        assertFalse(boolval("SELECT 'Hello' LIKE 'hello'"));
    }
}
