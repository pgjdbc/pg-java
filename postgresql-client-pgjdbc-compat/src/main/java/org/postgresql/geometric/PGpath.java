package org.postgresql.geometric;

import java.sql.SQLException;
import java.util.Arrays;
import org.postgresql.util.PGobject;

/**
 * pgjdbc-compatible PostgreSQL {@code path} geometric type (N4.3). A closed path renders as
 * {@code ((x1,y1),...)} and an open path as {@code [(x1,y1),...]}.
 */
public class PGpath extends PGobject {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    public boolean open;
    public PGpoint[] points;

    /** True when this value is SQL NULL; {@link #getValue()} then returns {@code null}. */
    public boolean isNull;

    public PGpath() {
        setType("path");
    }

    public PGpath(PGpoint[] points, boolean open) {
        this();
        this.points = points;
        this.open = open;
    }

    public PGpath(String value) throws SQLException {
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
        if (v.isEmpty()) {
            throw new SQLException("malformed path: " + value);
        }
        open = v.charAt(0) == '[';
        points = GeometryText.parsePoints(v);
    }

    @Override
    public String getValue() {
        if (isNull) {
            return null;
        }
        return GeometryText.renderPoints(open ? "[" : "(", points, open ? "]" : ")");
    }

    public boolean isOpen() {
        return open;
    }

    public boolean isClosed() {
        return !open;
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof PGpath other && open == other.open && Arrays.equals(points, other.points);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(points) * 31 + (open ? 1 : 0);
    }
}
