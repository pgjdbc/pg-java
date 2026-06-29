package com.jackdb.pgjava.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.CoreConnection;
import com.jackdb.pgjava.core.PgConnections;
import com.jackdb.pgjava.core.PgResultStream;
import com.jackdb.pgjava.core.QueryMode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Exercises the query-protocol modes (ADR-0012) against a real PostgreSQL (ADR-0003).
 *
 * <p>ADR-0012 defines four modes: SIMPLE inlines parameters client-side over the simple
 * query protocol, while EXTENDED, EXTENDED_FOR_PREPARED, and UNNAMED_ONLY use the extended
 * protocol's Parse/Bind/Execute. These tests prove parameter handling is correct in every
 * mode, that SIMPLE-mode client-side literal quoting escapes correctly, and that
 * multi-statement scripts and empty queries behave as the simple-query protocol prescribes.
 * Each mode test opens a fresh connection via try-with-resources so no statement state leaks
 * between modes.
 */
@Timeout(60)
class QueryModesIT extends AbstractPostgresIT {

    /** Opens a fresh connection for {@code mode}, decodes the single value of {@code sql} as int. */
    private static int selectIntInMode(QueryMode mode, String sql, List<Object> params) {
        try (CoreConnection c =
                        PgConnections.connect(connectionConfig().queryMode(mode).build());
                PgResultStream rs = c.execute(sql, params)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getInt(1);
        }
    }

    /** Opens a fresh connection for {@code mode}, decodes the single value of {@code sql} as a String. */
    private static String selectStringInMode(QueryMode mode, String sql, List<Object> params) {
        try (CoreConnection c =
                        PgConnections.connect(connectionConfig().queryMode(mode).build());
                PgResultStream rs = c.execute(sql, params)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void parameterizedQueryWorksInEachMode() {
        for (QueryMode mode : List.of(
                QueryMode.SIMPLE, QueryMode.EXTENDED, QueryMode.EXTENDED_FOR_PREPARED, QueryMode.UNNAMED_ONLY)) {
            assertEquals(123, selectIntInMode(mode, "SELECT $1::int4", List.<Object>of(123)), "mode " + mode);
        }
    }

    @Test
    void noParamQueryWorksInSimpleMode() {
        assertEquals("hello", selectStringInMode(QueryMode.SIMPLE, "SELECT 'hello'", List.of()));
    }

    @Test
    void multiStatementScriptExecutes() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            // A multi-statement simple-query script with side effects; we verify the effects
            // rather than assuming how multiple result sets are surfaced.
            c.execute("CREATE TEMP TABLE qm (x int); INSERT INTO qm VALUES (1),(2),(3)")
                    .close();

            try (PgResultStream rs = c.execute("SELECT count(*) FROM qm")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(3L, rs.currentRow().getLong(1));
            }
            try (PgResultStream rs = c.execute("SELECT sum(x) FROM qm")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(6L, rs.currentRow().getLong(1));
            }
        }
    }

    @Test
    void emptyQueryReturnsNoRows() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build());
                PgResultStream rs = c.execute("")) {
            // An empty query string is valid and yields an EmptyQueryResponse: no rows.
            assertFalse(rs.next());
        }
    }

    @Test
    void textValueRoundTripsInSimpleMode() {
        // SIMPLE mode inlines the parameter as a client-side literal, so this checks that the
        // single quote in the value is quoted/escaped correctly when building the SQL text.
        assertEquals("O'Brien", selectStringInMode(QueryMode.SIMPLE, "SELECT $1::text", List.<Object>of("O'Brien")));
    }
}
