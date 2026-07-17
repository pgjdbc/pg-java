package org.postgresql.geometric;

import java.io.Serializable;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.postgresql.util.PGobject;

/**
 * pgjdbc-compatible PostgreSQL {@code point} ({@code (x,y)}) geometric type (N4.3). The pg-java
 * driver has no dedicated geometric codec, so these values move over the wire as their canonical
 * text form; this class parses and renders that form so pgjdbc client code compiles and round-trips.
 */
public class PGpoint extends PGobject implements Serializable, Cloneable {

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
        String body = stripParens(value.trim());
        int comma = body.indexOf(',');
        if (comma < 0) {
            throw new SQLException("malformed point: " + value);
        }
        x = parseCoordinate(body.substring(0, comma), value);
        y = parseCoordinate(body.substring(comma + 1), value);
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

    static String stripParens(String s) {
        if (s.length() >= 2 && s.charAt(0) == '(' && s.charAt(s.length() - 1) == ')') {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    static double parseCoordinate(String token, String original) throws SQLException {
        try {
            return Double.parseDouble(token.trim());
        } catch (NumberFormatException e) {
            throw new SQLException("malformed geometry coordinate in: " + original, e);
        }
    }

    /**
     * Extracts the sequence of {@code (x,y)} points from a compound geometry text (e.g. a path or
     * polygon). An enclosing wrapper such as the outer parentheses of a closed path
     * ({@code ((0,0),(1,1))}) or the brackets of an open one is ignored: each innermost
     * parenthesized group is one point.
     */
    static PGpoint[] parsePoints(String s) throws SQLException {
        List<PGpoint> points = new ArrayList<>();
        int start = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                // A fresh opener; any earlier '(' was an enclosing wrapper, so restart from here.
                start = i;
            } else if (c == ')' && start >= 0) {
                points.add(new PGpoint(s.substring(start, i + 1)));
                start = -1;
            }
        }
        return points.toArray(new PGpoint[0]);
    }
}
