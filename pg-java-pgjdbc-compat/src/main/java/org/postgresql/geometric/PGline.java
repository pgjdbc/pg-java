package org.postgresql.geometric;

import java.io.Serializable;
import java.sql.SQLException;
import org.postgresql.util.PGobject;

/**
 * pgjdbc-compatible PostgreSQL {@code line} ({@code {a,b,c}}) infinite line, represented by the
 * linear equation {@code a*x + b*y + c = 0} (N4.3).
 */
public class PGline extends PGobject implements Serializable, Cloneable {

    public double a;
    public double b;
    public double c;

    public PGline() {
        setType("line");
    }

    public PGline(double a, double b, double c) {
        this();
        this.a = a;
        this.b = b;
        this.c = c;
    }

    public PGline(String value) throws SQLException {
        this();
        setValue(value);
    }

    @Override
    public void setValue(String value) throws SQLException {
        String v = value.trim();
        if (v.length() < 2 || v.charAt(0) != '{' || v.charAt(v.length() - 1) != '}') {
            throw new SQLException("malformed line: " + value);
        }
        String[] parts = v.substring(1, v.length() - 1).split(",");
        if (parts.length != 3) {
            throw new SQLException("a line requires exactly three coefficients: " + value);
        }
        a = PGpoint.parseCoordinate(parts[0], value);
        b = PGpoint.parseCoordinate(parts[1], value);
        c = PGpoint.parseCoordinate(parts[2], value);
    }

    @Override
    public String getValue() {
        return "{" + a + "," + b + "," + c + "}";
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
