package org.postgresql.geometric;

import java.sql.SQLException;
import org.postgresql.util.PGobject;

/**
 * pgjdbc-compatible PostgreSQL {@code line} ({@code {a,b,c}}) infinite line, represented by the
 * linear equation {@code a*x + b*y + c = 0} (N4.3).
 */
public class PGline extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    public double a;
    public double b;
    public double c;

    /** True when this value is SQL NULL; {@link #getValue()} then returns {@code null}. */
    public boolean isNull;

    public PGline() {
        setType("line");
    }

    public PGline(double a, double b, double c) {
        this();
        this.a = a;
        this.b = b;
        this.c = c;
    }

    /** The line through {@code (x1,y1)} and {@code (x2,y2)}, converted to coefficient form. */
    public PGline(double x1, double y1, double x2, double y2) {
        this();
        setCoefficientsFromPoints(x1, y1, x2, y2);
    }

    /** The line through {@code p1} and {@code p2}. */
    public PGline(PGpoint p1, PGpoint p2) {
        this();
        setCoefficientsFromPoints(p1.x, p1.y, p2.x, p2.y);
    }

    /** The line containing {@code lseg}. */
    public PGline(PGlseg lseg) {
        this();
        PGpoint p1 = lseg.point[0];
        PGpoint p2 = lseg.point[1];
        setCoefficientsFromPoints(p1.x, p1.y, p2.x, p2.y);
    }

    public PGline(String value) throws SQLException {
        this();
        setValue(value);
    }

    /** pgjdbc's two-point conversion: a vertical line becomes {@code -1*x + 0*y + x1 = 0}. */
    private void setCoefficientsFromPoints(double x1, double y1, double x2, double y2) {
        if (x1 == x2) {
            a = -1;
            b = 0;
        } else {
            a = (y2 - y1) / (x2 - x1);
            b = -1;
        }
        c = y1 - a * x1;
    }

    @Override
    public void setValue(String value) throws SQLException {
        if (value == null) {
            isNull = true;
            return;
        }
        isNull = false;
        String v = value.trim();
        if (v.length() < 2 || v.charAt(0) != '{' || v.charAt(v.length() - 1) != '}') {
            throw new SQLException("malformed line: " + value);
        }
        String[] parts = v.substring(1, v.length() - 1).split(",");
        if (parts.length != 3) {
            throw new SQLException("a line requires exactly three coefficients: " + value);
        }
        a = GeometryText.parseCoordinate(parts[0], value);
        b = GeometryText.parseCoordinate(parts[1], value);
        c = GeometryText.parseCoordinate(parts[2], value);
    }

    @Override
    public String getValue() {
        return isNull ? null : "{" + a + "," + b + "," + c + "}";
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PGline other && a == other.a && b == other.b && c == other.c;
    }

    @Override
    public int hashCode() {
        return (Double.hashCode(a) * 31 + Double.hashCode(b)) * 31 + Double.hashCode(c);
    }
}
