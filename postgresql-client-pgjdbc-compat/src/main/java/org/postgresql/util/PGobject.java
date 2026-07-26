package org.postgresql.util;

import java.io.Serializable;
import java.sql.SQLException;

/**
 * pgjdbc-compatible container for a PostgreSQL value carried as its text representation, keyed by
 * type name (N4.3). This is the base class for the geometric types and {@code PGInterval}, and the
 * value carrier that {@code addDataType}-style custom types extend.
 *
 * <p>It is deliberately connection-free: {@code getValue()}/{@code toString()} yield the type's text
 * form, which the driver binds under the unspecified OID (the server infers the type from context)
 * and which subclasses parse in {@link #setValue(String)}.
 */
public class PGobject implements Serializable, Cloneable, org.postgresql.client.jdbc.SqlLiteral {

    /** Serialization identity, fixed so a recompile does not break deserialization
     * across driver versions -- these cross process boundaries in app servers. */
    private static final long serialVersionUID = 1L;

    protected String type;
    protected String value;

    /**
     * How this value appears in {@code PreparedStatement#toString()}'s interpolated form, matching
     * pgjdbc's rendering: a hex-format bytea renders bare ({@code '\x..'::bytea}); anything else
     * renders as a parenthesized, quoted, type-cast literal ({@code ('a''b'::bytea)}).
     */
    @Override
    public String toSqlLiteral() {
        if (value == null) {
            return "NULL";
        }
        if ("bytea".equals(type) && value.startsWith("\\x")) {
            return "'" + value + "'::bytea";
        }
        return "('" + value.replace("'", "''") + "'::" + type + ")";
    }

    /** No-argument constructor required so the type can be instantiated reflectively. */
    public PGobject() {}

    /** Sets the PostgreSQL type name this value represents (e.g. {@code "json"}, {@code "point"}). */
    public void setType(String type) {
        this.type = type;
    }

    /** Returns the PostgreSQL type name, or {@code null} if unset. */
    public String getType() {
        return type;
    }

    /**
     * Sets the text value. Subclasses override to parse the value into structured fields and throw
     * {@link SQLException} on a malformed representation.
     */
    public void setValue(String value) throws SQLException {
        this.value = value;
    }

    /** Returns the text value, or {@code null} when this object holds SQL NULL. */
    public String getValue() {
        return value;
    }

    /** Returns {@code true} when this object holds SQL NULL (a null value). */
    public boolean isNull() {
        return getValue() == null;
    }

    /** Two {@code PGobject}s are equal when their values are equal (matching pgjdbc). */
    @Override
    public boolean equals(Object obj) {
        if (obj instanceof PGobject other) {
            String otherValue = other.getValue();
            return value == null ? otherValue == null : value.equals(otherValue);
        }
        return false;
    }

    @Override
    public int hashCode() {
        return value == null ? 0 : value.hashCode();
    }

    /** Returns a shallow copy; the {@code String} fields are immutable, so the copy is independent. */
    @Override
    public Object clone() throws CloneNotSupportedException {
        return super.clone();
    }

    /** Returns the text value, matching pgjdbc so a {@code PGobject} binds as its value. */
    @Override
    public String toString() {
        return getValue();
    }
}
