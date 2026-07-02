package org.postgresql.geometric;

import java.io.Serializable;
import java.sql.SQLException;
import java.util.Arrays;
import org.postgresql.util.PGobject;

/** pgjdbc-compatible PostgreSQL {@code polygon} ({@code ((x1,y1),(x2,y2),...)}) type (N4.3). */
public class PGpolygon extends PGobject implements Serializable, Cloneable {

    public PGpoint[] points;

    public PGpolygon() {
        setType("polygon");
    }

    public PGpolygon(PGpoint[] points) {
        this();
        this.points = points;
    }

    public PGpolygon(String value) throws SQLException {
        this();
        setValue(value);
    }

    @Override
    public void setValue(String value) throws SQLException {
        points = PGpoint.parsePoints(value);
    }

    @Override
    public String getValue() {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < points.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(points[i]);
        }
        return sb.append(')').toString();
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PGpolygon other && Arrays.equals(points, other.points);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(points);
    }
}
