package org.postgresql.geometric;

import java.sql.SQLException;
import java.util.Objects;
import org.postgresql.util.PGobject;

/** pgjdbc-compatible PostgreSQL {@code circle} ({@code <(x,y),r>}) geometric type (N4.3). */
public class PGcircle extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    public PGpoint center;
    public double radius;

    /** True when this value is SQL NULL; {@link #getValue()} then returns {@code null}. */
    public boolean isNull;

    public PGcircle() {
        setType("circle");
    }

    public PGcircle(double x, double y, double radius) {
        this(new PGpoint(x, y), radius);
    }

    public PGcircle(PGpoint center, double radius) {
        this();
        this.center = center;
        this.radius = radius;
    }

    public PGcircle(String value) throws SQLException {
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
        String v = value.trim();
        int close = v.indexOf(')');
        if (v.isEmpty() || v.charAt(0) != '<' || close < 0) {
            throw new SQLException("malformed circle: " + value);
        }
        center = new PGpoint(v.substring(1, close + 1));
        int comma = v.indexOf(',', close);
        if (comma < 0) {
            throw new SQLException("malformed circle (missing radius): " + value);
        }
        String radiusText = v.substring(comma + 1).replace(">", "").trim();
        radius = GeometryText.parseCoordinate(radiusText, value);
    }

    @Override
    public String getValue() {
        return isNull ? null : "<" + center + "," + radius + ">";
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PGcircle other && radius == other.radius && Objects.equals(center, other.center);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(center) * 31 + Double.hashCode(radius);
    }
}
