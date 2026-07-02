package org.postgresql.geometric;

import java.io.Serializable;
import java.sql.SQLException;
import java.util.Arrays;
import org.postgresql.util.PGobject;

/** pgjdbc-compatible PostgreSQL {@code lseg} ({@code [(x1,y1),(x2,y2)]}) line segment (N4.3). */
public class PGlseg extends PGobject implements Serializable, Cloneable {

    public PGpoint[] point;

    public PGlseg() {
        setType("lseg");
    }

    public PGlseg(double x1, double y1, double x2, double y2) {
        this(new PGpoint(x1, y1), new PGpoint(x2, y2));
    }

    public PGlseg(PGpoint p1, PGpoint p2) {
        this();
        point = new PGpoint[] {p1, p2};
    }

    public PGlseg(String value) throws SQLException {
        this();
        setValue(value);
    }

    @Override
    public void setValue(String value) throws SQLException {
        PGpoint[] points = PGpoint.parsePoints(value);
        if (points.length != 2) {
            throw new SQLException("an lseg requires exactly two points: " + value);
        }
        point = points;
    }

    @Override
    public String getValue() {
        return "[" + point[0] + "," + point[1] + "]";
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PGlseg other && Arrays.equals(point, other.point);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(point);
    }
}
