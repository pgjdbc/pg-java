package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Round-trips bool (Java Boolean) and bytea (Java byte[]) through a real PostgreSQL: a Java
 * value is bound as a parameter, cast to the target type by the server, and decoded back. For
 * bool this also exercises the BoolCodec against the spellings the server may emit, and for
 * bytea it covers all 256 byte values, the empty array, and hex literals, plus SQL NULL
 * (ADR-0011, ADR-0003).
 */
@Timeout(60)
class BooleanBinaryTypesIT extends AbstractPostgresIT {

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
    void boolRoundTrips() {
        assertEquals(Boolean.TRUE, roundTrip("bool", Boolean.TRUE, Boolean.class));
        assertEquals(Boolean.FALSE, roundTrip("bool", Boolean.FALSE, Boolean.class));
        try (PgResultStream rs = connection.execute("SELECT true, false")) {
            assertTrue(rs.next());
            assertTrue(rs.currentRow().getBoolean(1));
            assertEquals(Boolean.FALSE, rs.currentRow().getBoolean(2));
        }
    }

    @Test
    void boolLiteralSpellings() {
        // Postgres outputs bool as 't'/'f', so every accepted input spelling decodes cleanly.
        assertEquals(Boolean.TRUE, selectAs("SELECT true", Boolean.class));
        assertEquals(Boolean.FALSE, selectAs("SELECT false", Boolean.class));
        assertEquals(Boolean.TRUE, selectAs("SELECT 't'::bool", Boolean.class));
        assertEquals(Boolean.FALSE, selectAs("SELECT 'f'::bool", Boolean.class));
        assertEquals(Boolean.TRUE, selectAs("SELECT 'yes'::bool", Boolean.class));
        assertEquals(Boolean.FALSE, selectAs("SELECT 'no'::bool", Boolean.class));
        assertEquals(Boolean.TRUE, selectAs("SELECT '1'::bool", Boolean.class));
        assertEquals(Boolean.FALSE, selectAs("SELECT '0'::bool", Boolean.class));
    }

    @Test
    void byteaRoundTrips() {
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) {
            all[i] = (byte) i;
        }
        assertArrayEquals(all, roundTrip("bytea", all, byte[].class));

        byte[] empty = {};
        assertArrayEquals(empty, roundTrip("bytea", empty, byte[].class));
    }

    @Test
    void byteaHexLiteralDecodes() {
        byte[] expected = {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF};
        assertArrayEquals(expected, selectAs("SELECT '\\xDEADBEEF'::bytea", byte[].class));
    }

    @Test
    void nullBoolAndBytea() {
        assertNull(roundTrip("bool", null, Boolean.class));
        try (PgResultStream rs = connection.execute("SELECT NULL::bytea", List.of())) {
            assertTrue(rs.next());
            assertNull(rs.currentRow().getBytes(1));
        }
    }
}
