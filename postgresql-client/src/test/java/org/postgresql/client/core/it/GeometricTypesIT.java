package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Reads the PostgreSQL geometric family (point, line, lseg, box, path, polygon, circle) against
 * a real server (ADR-0011, ADR-0003). The driver has no dedicated codec for the geometric types,
 * so {@code getObject}/{@code get(int, Class)} would have nothing to decode them with; instead
 * {@link org.postgresql.client.core.Row#getString(int)} returns the raw column text (a UTF-8 decode of
 * the wire bytes) for any type, so each geometric value is asserted by its canonical text form.
 * Geometric operators that yield scalars (distance, containment) are read with {@code getDouble}
 * and {@code getBoolean}.
 */
@Timeout(60)
class GeometricTypesIT extends AbstractPostgresIT {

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

    /** Runs {@code sql} and returns the raw text of the single column, bypassing codec resolution. */
    private static String text(String sql) {
        try (PgResultStream rs = connection.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getString(1);
        }
    }

    @Test
    void pointText() {
        assertEquals("(1,2)", text("SELECT '(1,2)'::point"));
    }

    @Test
    void lsegAndBoxText() {
        assertEquals("[(0,0),(1,1)]", text("SELECT '[(0,0),(1,1)]'::lseg"));
        // box normalizes its corners so the upper-right point is listed first.
        assertEquals("(2,2),(0,0)", text("SELECT '((0,0),(2,2))'::box"));
    }

    @Test
    void circleText() {
        assertEquals("<(0,0),5>", text("SELECT '<(0,0),5>'::circle"));
    }

    @Test
    void pathAndPolygonText() {
        assertEquals("((0,0),(1,0),(1,1))", text("SELECT '((0,0),(1,0),(1,1))'::polygon"));
        assertEquals("[(0,0),(1,1),(2,0)]", text("SELECT '[(0,0),(1,1),(2,0)]'::path"));
    }

    @Test
    void pointDistanceOperator() {
        try (PgResultStream rs = connection.execute("SELECT point '(0,0)' <-> point '(3,4)'")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(5.0, rs.currentRow().getDouble(1), 1e-9);
        }
    }

    @Test
    void boxContainsPoint() {
        try (PgResultStream rs = connection.execute("SELECT box '((0,0),(2,2))' @> point '(1,1)'")) {
            assertTrue(rs.next(), "expected one row");
            assertTrue(rs.currentRow().getBoolean(1));
        }
    }

    @Test
    void lineText() {
        assumeServerAtLeast("the fully implemented line type", 9, 4);
        assertEquals("{1,-1,0}", text("SELECT '{1,-1,0}'::line"));
    }
}
