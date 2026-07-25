package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.CorePreparedStatement;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * getString parity against the server's own text output (N1.21), across every codec family. For
 * each (type, expression) sample one query returns the oracle -- {@code CAST(v AS text)} by
 * default, or the type's output function where the cast diverges from the wire form (bool) --
 * always text on the wire, next to the typed value itself, and getString of both columns must
 * match within that single execution. The query runs twice: over the simple protocol (the typed column
 * arrives as text, so getString is a passthrough) and over the prepared/named path (binary wire
 * format wherever the codec prefers it, exercising the textValue renderings). Comparing inside
 * one execution keeps volatile expressions like {@code now()} valid samples.
 *
 * <p>This is deliberately future-proof: a codec that later flips to binary-preferring is
 * automatically held to the same parity bar without touching this test.
 *
 * <p>Documented exclusions: float4/float8 (Java's Double.toString differs from PostgreSQL's
 * shortest-round-trip form, e.g. "0.0" vs "0" -- a known open divergence), char(n) (the
 * bpchar-to-text cast makes the oracle itself ambiguous about padding), and arrays of temporal
 * types (elements render through their text-encode 'T' form inside array literals).
 */
class GetStringServerTextParityIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void connect() {
        connection = PgConnections.connect(connectionConfig().build());
        connection.execute("SET TimeZone TO 'UTC'").close();
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    private record Sample(String type, String expression, String oracle) {
        Sample(String type, String expression) {
            this(type, expression, "cast(v as text)");
        }

        String sql() {
            return "select " + oracle + ", v from (select cast(" + expression + " as " + type + ") as v) s";
        }

        @Override
        public String toString() {
            return type + " " + expression;
        }
    }

    private static List<Sample> samples() {
        List<Sample> samples = new ArrayList<>(List.of(
                // bool is the one common type whose cast to text ('true'/'false') differs from
                // its output function ('t'/'f'). The wire text format -- what psql shows and
                // what getString reports, matching pgjdbc -- is the output function, so the
                // oracle asks for boolout explicitly.
                new Sample("bool", "'true'", "boolout(v)::text"),
                new Sample("bool", "'false'", "boolout(v)::text"),
                new Sample("int2", "'0'"),
                new Sample("int2", "'-32768'"),
                new Sample("int4", "'2147483647'"),
                new Sample("int4", "'-2147483648'"),
                new Sample("int8", "'9223372036854775807'"),
                new Sample("int8", "'-9223372036854775808'"),
                new Sample("oid", "'4294967295'"),
                new Sample("numeric", "'0'"),
                new Sample("numeric", "'1.50'"),
                new Sample("numeric", "'-12345.6789'"),
                new Sample("numeric", "'0.0000001'"), // E-notation trap: PG prints plain digits
                new Sample("numeric", "'10000000000'"),
                new Sample("numeric", "'NaN'"),
                new Sample("text", "'hello'"),
                new Sample("text", "''"),
                new Sample("varchar(10)", "'abc'"),
                new Sample("bytea", "'\\xdeadbeef'"),
                new Sample("uuid", "'123e4567-e89b-12d3-a456-426614174000'"),
                new Sample("date", "'2024-01-15'"),
                new Sample("date", "'0044-03-15 BC'"),
                new Sample("date", "'10000-01-01'"),
                new Sample("date", "'infinity'"),
                new Sample("date", "'-infinity'"),
                new Sample("date", "current_date"),
                new Sample("time", "'00:00'"),
                new Sample("time", "'12:34:56'"),
                new Sample("time", "'12:34:56.5'"),
                new Sample("time", "'12:34:56.000789'"),
                new Sample("time", "'24:00:00'"),
                new Sample("timetz", "'12:34:56+05:30'"),
                new Sample("timestamp", "'2024-01-15 12:34:56'"),
                new Sample("timestamp", "'2024-01-15 12:00'"),
                new Sample("timestamp", "'2024-01-15 12:34:56.5'"),
                new Sample("timestamp", "'0044-03-15 12:00:00 BC'"),
                new Sample("timestamp", "'infinity'"),
                new Sample("timestamp", "localtimestamp"),
                new Sample("timestamptz", "'2024-01-15 12:34:56+02'"),
                new Sample("timestamptz", "'2024-06-15 00:00:00.25+00'"),
                new Sample("timestamptz", "'0044-03-15 12:00:00+00 BC'"),
                new Sample("timestamptz", "'infinity'"),
                new Sample("timestamptz", "now()"),
                new Sample("interval", "'1 year 2 mons 3 days 04:05:06.5'"),
                new Sample("inet", "'192.168.1.10/24'"),
                new Sample("int4[]", "'{1,2,3}'"),
                new Sample("int4[]", "'{}'"),
                new Sample("int4[]", "'{{1,2},{3,4}}'"),
                new Sample("int8[]", "'{9223372036854775807,NULL}'"),
                new Sample("numeric[]", "'{1.50,NULL,-2.25}'"),
                new Sample("bool[]", "'{t,f,NULL}'"),
                // Array quoting/escaping: a space, an embedded double quote, an embedded
                // backslash, NULL, and the empty string (built via ARRAY[...] to keep the
                // source escaping sane; standard_conforming_strings is forced on).
                new Sample("text[]", "array['a', 'b c', 'd\"e', 'x\\y', NULL, '']"),
                new Sample("uuid[]", "'{123e4567-e89b-12d3-a456-426614174000}'"),
                new Sample("date[]", "'{2024-01-15,NULL}'")));
        if (serverAtLeast(9, 2)) {
            samples.add(new Sample("json", "'{\"a\": 1, \"b\": [true, null]}'"));
            samples.add(new Sample("int4range", "'[1,10)'"));
        }
        if (serverAtLeast(9, 4)) {
            samples.add(new Sample("jsonb", "'{\"a\": 1}'"));
        }
        return samples;
    }

    /** Asserts getString(typed column) == getString(oracle column) within one open stream. */
    private static String assertRowParity(PgResultStream rs, Sample sample, String wire, List<String> failures) {
        assertTrue(rs.next(), sample.toString());
        String oracle = rs.currentRow().getString(1);
        String typed = rs.currentRow().getString(2);
        if (!oracle.equals(typed)) {
            failures.add(sample + " (" + wire + " wire): expected <" + oracle + "> got <" + typed + ">");
        }
        return oracle;
    }

    @Test
    void getStringMatchesServerTextInBothWireFormats() {
        List<String> failures = new ArrayList<>();
        for (Sample sample : samples()) {
            // Simple protocol: every column arrives in text format; getString is a passthrough.
            try (PgResultStream rs = connection.execute(sample.sql())) {
                assertRowParity(rs, sample, "text", failures);
            }
            // Prepared/named path: the format vector requests binary wherever the codec
            // prefers it, so this exercises the textValue renderings against the oracle.
            try (CorePreparedStatement ps = connection.prepare(sample.sql())) {
                try (PgResultStream rs = ps.execute(List.of())) {
                    assertRowParity(rs, sample, "preferred", failures);
                }
            }
        }
        assertTrue(
                failures.isEmpty(),
                () -> failures.size() + " getString parity mismatches:\n  " + String.join("\n  ", failures));
    }

    @Test
    void timestamptzParityHoldsInNonUtcSessionZones() {
        // The binary timestamptz render depends on the session zone; sweep a DST zone in both
        // winter and summer, a half-hour zone, and a plain positive-offset zone.
        List<String> expressions =
                List.of("'2024-01-15 12:34:56+00'", "'2024-07-15 12:34:56+00'", "'2024-03-10 06:30:00.5+00'", "now()");
        try {
            for (String zone : List.of("America/New_York", "Asia/Kolkata", "Europe/Berlin")) {
                connection.execute("SET TimeZone TO '" + zone + "'").close();
                for (String expression : expressions) {
                    Sample sample = new Sample("timestamptz", expression);
                    try (CorePreparedStatement ps = connection.prepare(sample.sql());
                            PgResultStream rs = ps.execute(List.of())) {
                        assertTrue(rs.next(), sample.toString());
                        assertEquals(
                                rs.currentRow().getString(1),
                                rs.currentRow().getString(2),
                                "timestamptz " + expression + " in zone " + zone);
                    }
                }
            }
        } finally {
            connection.execute("SET TimeZone TO 'UTC'").close();
        }
    }
}
