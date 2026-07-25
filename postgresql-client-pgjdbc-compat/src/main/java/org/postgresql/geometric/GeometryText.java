package org.postgresql.geometric;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared text parsing/rendering for the geometric value types: coordinate and point-list handling
 * used by every compound type ({@code PGline}, {@code PGpath}, {@code PGpolygon}, {@code PGbox},
 * {@code PGlseg}, {@code PGcircle}), previously hung off {@code PGpoint}.
 */
final class GeometryText {

    private GeometryText() {}

    /** Strips one enclosing pair of parentheses, if present. */
    static String stripParens(String s) {
        if (s.length() >= 2 && s.charAt(0) == '(' && s.charAt(s.length() - 1) == ')') {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /** Parses one coordinate token, reporting the full original text on a malformed value. */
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

    /** Renders a comma-separated point list between {@code prefix} and {@code suffix}. */
    static String renderPoints(String prefix, PGpoint[] points, String suffix) {
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < points.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(points[i]);
        }
        return sb.append(suffix).toString();
    }
}
