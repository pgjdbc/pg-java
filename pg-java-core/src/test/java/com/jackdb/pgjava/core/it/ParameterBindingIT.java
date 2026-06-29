package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Exercises the extended-protocol Bind path against a real PostgreSQL: parameters are sent
 * out-of-band via Parse/Bind rather than spliced into SQL text, so this verifies the binding
 * mechanics themselves -- positional ordering, arity, repeated placeholders, heterogeneous
 * types, untyped NULLs with explicit casts, and special characters that need no escaping
 * because values never pass through the parser (ADR-0012 prepared-statement/parameter
 * handling, ADR-0003 integration tests on Testcontainers).
 */
@Timeout(60)
class ParameterBindingIT extends AbstractPostgresIT {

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

    @Test
    void manyParameters() {
        try (PgResultStream rs = connection.execute(
                "SELECT $1::int4 + $2::int4 + $3::int4 + $4::int4 + $5::int4",
                List.<Object>of(1, 2, 3, 4, 5))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(15, rs.currentRow().getInt(1));
        }

        try (PgResultStream rs = connection.execute(
                "SELECT $1::int4 + $2::int4 + $3::int4 + $4::int4 + $5::int4"
                        + " + $6::int4 + $7::int4 + $8::int4 + $9::int4 + $10::int4",
                List.<Object>of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(55, rs.currentRow().getInt(1));
        }
    }

    @Test
    void mixedTypeParameters() {
        try (PgResultStream rs = connection.execute(
                "SELECT $1::int4, $2::text, $3::bool, $4::float8",
                List.<Object>of(7, "hi", true, 2.5))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(7, rs.currentRow().getInt(1));
            assertEquals("hi", rs.currentRow().getString(2));
            assertEquals(Boolean.TRUE, rs.currentRow().get(3, Boolean.class));
            assertEquals(2.5, rs.currentRow().getDouble(4));
        }
    }

    @Test
    void repeatedParameterReference() {
        try (PgResultStream rs = connection.execute(
                "SELECT $1::int4 + $1::int4", List.<Object>of(21))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(42, rs.currentRow().getInt(1));
        }
    }

    @Test
    void nullParameterWithCast() {
        try (PgResultStream rs = connection.execute(
                "SELECT $1::int4 IS NULL", Collections.singletonList(null))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(Boolean.TRUE, rs.currentRow().get(1, Boolean.class));
        }

        try (PgResultStream rs = connection.execute(
                "SELECT $1::text", Collections.singletonList(null))) {
            assertTrue(rs.next(), "expected one row");
            assertNull(rs.currentRow().getString(1));
        }
    }

    @Test
    void parameterOrderIsRespected() {
        try (PgResultStream rs = connection.execute(
                "SELECT $1::text || $2::text || $3::text", List.<Object>of("a", "b", "c"))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals("abc", rs.currentRow().getString(1));
        }
    }

    @Test
    void emptyParameterListForNoParamSql() {
        try (PgResultStream rs = connection.execute("SELECT 1", List.of())) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(1, rs.currentRow().getInt(1));
        }
    }

    @Test
    void textParameterWithSpecialChars() {
        // Quotes, a backslash, and a newline: the extended protocol carries the value
        // out-of-band, so it round-trips byte-for-byte with no SQL escaping involved.
        String value = "a'b\\c\nd";
        try (PgResultStream rs = connection.execute(
                "SELECT $1::text", Collections.singletonList(value))) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(value, rs.currentRow().getString(1));
        }
    }
}
