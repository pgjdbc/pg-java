package org.postgresql.geometric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/** Connection-free text round-trip tests for the pgjdbc-compatible geometric types (N4.3). */
class GeometricTypesTest {

    @Test
    void pointRoundTrip() throws SQLException {
        PGpoint p = new PGpoint("(1,2)");
        assertEquals(1.0, p.x);
        assertEquals(2.0, p.y);
        assertEquals("point", p.getType());
        assertEquals(new PGpoint(1, 2), new PGpoint(p.getValue()));
    }

    @Test
    void lsegRoundTrip() throws SQLException {
        PGlseg s = new PGlseg("[(0,0),(1,1)]");
        assertEquals(new PGpoint(0, 0), s.point[0]);
        assertEquals(new PGpoint(1, 1), s.point[1]);
        assertEquals(new PGlseg(0, 0, 1, 1), new PGlseg(s.getValue()));
    }

    @Test
    void boxRoundTrip() throws SQLException {
        PGbox b = new PGbox("(2,2),(0,0)");
        assertEquals(new PGpoint(2, 2), b.point[0]);
        assertEquals(new PGpoint(0, 0), b.point[1]);
        assertEquals(new PGbox(2, 2, 0, 0), new PGbox(b.getValue()));
    }

    @Test
    void closedAndOpenPath() throws SQLException {
        PGpath closed = new PGpath("((0,0),(1,1),(2,0))");
        assertTrue(closed.isClosed());
        assertEquals(3, closed.points.length);
        assertEquals(closed, new PGpath(closed.getValue()));

        PGpath open = new PGpath("[(0,0),(1,1)]");
        assertTrue(open.isOpen());
        assertFalse(open.isClosed());
        assertEquals(open, new PGpath(open.getValue()));
    }

    @Test
    void polygonRoundTrip() throws SQLException {
        PGpolygon poly = new PGpolygon("((0,0),(1,1),(2,0))");
        assertEquals(3, poly.points.length);
        assertEquals(poly, new PGpolygon(poly.getValue()));
    }

    @Test
    void circleRoundTrip() throws SQLException {
        PGcircle c = new PGcircle("<(1,2),3>");
        assertEquals(new PGpoint(1, 2), c.center);
        assertEquals(3.0, c.radius);
        assertEquals(new PGcircle(1, 2, 3), new PGcircle(c.getValue()));
    }

    @Test
    void lineRoundTrip() throws SQLException {
        PGline line = new PGline("{1,2,3}");
        assertEquals(1.0, line.a);
        assertEquals(2.0, line.b);
        assertEquals(3.0, line.c);
        assertEquals(new PGline(1, 2, 3), new PGline(line.getValue()));
    }

    @Test
    void malformedValuesThrow() {
        assertThrows(SQLException.class, () -> new PGpoint("nope"));
        assertThrows(SQLException.class, () -> new PGlseg("[(0,0)]"));
        assertThrows(SQLException.class, () -> new PGcircle("(1,2),3"));
        assertThrows(SQLException.class, () -> new PGline("{1,2}"));
    }
}
