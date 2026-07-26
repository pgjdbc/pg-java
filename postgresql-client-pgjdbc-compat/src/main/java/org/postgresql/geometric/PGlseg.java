package org.postgresql.geometric;

import java.sql.SQLException;
import java.util.Arrays;
import org.postgresql.util.PGobject;

/** pgjdbc-compatible PostgreSQL {@code lseg} ({@code [(x1,y1),(x2,y2)]}) line segment (N4.3). */
public class PGlseg extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    public PGpoint[] point;

    /** True when this value is SQL NULL; {@link #getValue()} then returns {@code null}. */
    public boolean isNull;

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
        if (value == null) {
            isNull = true;
            return;
        }
        isNull = false;
        PGpoint[] points = GeometryText.parsePoints(value);
        if (points.length != 2) {
            throw new SQLException("an lseg requires exactly two points: " + value);
        }
        point = points;
    }

    @Override
    public String getValue() {
        return isNull ? null : "[" + point[0] + "," + point[1] + "]";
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
