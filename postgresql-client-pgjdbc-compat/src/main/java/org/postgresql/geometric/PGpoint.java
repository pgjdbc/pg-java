package org.postgresql.geometric;

import java.sql.SQLException;
import org.postgresql.util.PGobject;

/**
 * pgjdbc-compatible PostgreSQL {@code point} ({@code (x,y)}) geometric type (N4.3). The pg-java
 * driver has no dedicated geometric codec, so these values move over the wire as their canonical
 * text form; this class parses and renders that form so pgjdbc client code compiles and round-trips.
 */
public class PGpoint extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    public double x;
    public double y;

    /** True when this value is SQL NULL; {@link #getValue()} then returns {@code null}. */
    public boolean isNull;

    public PGpoint() {
        setType("point");
    }

    public PGpoint(double x, double y) {
        this();
        this.x = x;
        this.y = y;
    }

    public PGpoint(String value) throws SQLException {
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
        String body = GeometryText.stripParens(value.trim());
        int comma = body.indexOf(',');
        if (comma < 0) {
            throw new SQLException("malformed point: " + value);
        }
        x = GeometryText.parseCoordinate(body.substring(0, comma), value);
        y = GeometryText.parseCoordinate(body.substring(comma + 1), value);
    }

    @Override
    public String getValue() {
        return isNull ? null : "(" + x + "," + y + ")";
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof PGpoint p) {
            return x == p.x && y == p.y;
        }
        return false;
    }

    @Override
    public int hashCode() {
        long bits = Double.doubleToLongBits(x) * 31 + Double.doubleToLongBits(y);
        return (int) (bits ^ (bits >>> 32));
    }
}
