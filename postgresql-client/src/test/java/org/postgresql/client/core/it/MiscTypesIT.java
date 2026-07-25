package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises the miscellaneous scalar types against a real PostgreSQL: uuid (decoded to
 * {@link java.util.UUID}), json/jsonb, the network address types (inet, cidr, macaddr,
 * macaddr8), xml, and the bit/varbit strings (all carried as their raw server text). A Java
 * value is bound as a parameter or produced by a literal cast, then decoded back to confirm
 * the codec round-trips and that SQL NULL maps to {@code null} (ADR-0011, ADR-0003).
 */
@Timeout(60)
class MiscTypesIT extends AbstractPostgresIT {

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

    /** Binds {@code value}, casts it to {@code pgType} on the server, and decodes it back as {@code type}. */
    private static <T> T roundTrip(String pgType, Object value, Class<T> type) {
        try (PgResultStream rs = connection.execute("SELECT $1::" + pgType, Collections.singletonList(value))) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    /** Decodes the single value produced by {@code sql} as {@code type}. */
    private static <T> T selectAs(String sql, Class<T> type) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().get(1, type);
        }
    }

    @Test
    void uuidRoundTrips() {
        UUID u = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        assertEquals(u, roundTrip("uuid", u, UUID.class));
        assertEquals(u, selectAs("SELECT '123e4567-e89b-12d3-a456-426614174000'::uuid", UUID.class));
    }

    @Test
    void jsonDecodes() {
        assumeServerAtLeast("json type", 9, 2);
        // json preserves the input text verbatim, including the space after the colon.
        assertEquals("{\"a\": 1}", selectAs("SELECT '{\"a\": 1}'::json", String.class));
    }

    @Test
    void jsonbNormalizes() {
        assumeServerAtLeast("jsonb", 9, 4);
        // jsonb is canonicalized (keys reordered, normalized whitespace), so check contents.
        String result = selectAs("SELECT '{\"b\":2, \"a\":1}'::jsonb", String.class);
        assertTrue(result.contains("\"a\": 1"), "expected canonical 'a' key, got: " + result);
        assertTrue(result.contains("\"b\": 2"), "expected canonical 'b' key, got: " + result);
    }

    @Test
    void inetAndCidrDecode() {
        assertEquals("192.168.1.1", selectAs("SELECT '192.168.1.1'::inet", String.class));
        assertEquals("10.0.0.0/8", selectAs("SELECT '10.0.0.0/8'::cidr", String.class));
    }

    @Test
    void macaddrDecodes() {
        assertEquals("08:00:2b:01:02:03", selectAs("SELECT '08:00:2b:01:02:03'::macaddr", String.class));
    }

    @Test
    void xmlDecodes() {
        assertEquals("<a>x</a>", selectAs("SELECT '<a>x</a>'::xml", String.class));
    }

    @Test
    void bitDecodes() {
        assertEquals("101", selectAs("SELECT B'101'::bit(3)", String.class));
        assertEquals("1010", selectAs("SELECT B'1010'::varbit", String.class));
    }

    @Test
    void nullUuid() {
        assertNull(roundTrip("uuid", null, UUID.class));
        if (serverAtLeast(9, 2)) {
            assertNull(selectAs("SELECT NULL::json", String.class));
        }
    }
}
