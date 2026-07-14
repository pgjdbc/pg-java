package com.jackdb.pgjava.jdbc;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A JDBC {@link Array} over a core array value (C23.16 slice / type-system integration). The core
 * array codec decodes a PostgreSQL array to a (possibly nested) {@link List}; this adapts it to
 * {@code java.sql.Array}, exposing the element type from {@link PgTypes} and materializing the
 * elements as a Java array (nested arrays for multi-dimensional values).
 */
final class PgArray implements Array {

    private final List<?> elements;
    private final int elementOid;

    PgArray(List<?> elements, int elementOid) {
        this.elements = elements;
        this.elementOid = elementOid;
    }

    /** The backing (possibly nested) element list, for binding this array as a parameter. */
    List<?> elements() {
        return elements;
    }

    /** Converts a (possibly nested) Java {@code Object[]} into the nested-list form arrays bind as. */
    static List<Object> toList(Object[] array) {
        List<Object> out = new ArrayList<>(array.length);
        for (Object element : array) {
            out.add(element instanceof Object[] nested ? toList(nested) : element);
        }
        return out;
    }

    @Override
    public String getBaseTypeName() {
        return PgTypes.typeName(elementOid);
    }

    @Override
    public int getBaseType() {
        return PgTypes.sqlType(elementOid);
    }

    @Override
    public Object getArray() {
        return toArray(elements);
    }

    @Override
    public Object getArray(Map<String, Class<?>> map) {
        return getArray();
    }

    @Override
    public Object getArray(long index, int count) throws SQLException {
        return toArray(slice(index, count));
    }

    @Override
    public Object getArray(long index, int count, Map<String, Class<?>> map) throws SQLException {
        return getArray(index, count);
    }

    private List<?> slice(long index, int count) throws SQLException {
        if (index < 1 || count < 0 || index - 1 + count > elements.size()) {
            throw new SQLException("array slice out of range: index=" + index + ", count=" + count);
        }
        return elements.subList((int) (index - 1), (int) (index - 1) + count);
    }

    /** Materializes a (possibly nested) list to a Java array, recursing into nested lists. */
    private static Object[] toArray(List<?> list) {
        Object[] out = new Object[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Object value = list.get(i);
            out[i] = value instanceof List<?> nested ? toArray(nested) : value;
        }
        return out;
    }

    @Override
    public ResultSet getResultSet() throws SQLException {
        throw new SQLFeatureNotSupportedException("Array.getResultSet is not supported");
    }

    @Override
    public ResultSet getResultSet(Map<String, Class<?>> map) throws SQLException {
        throw new SQLFeatureNotSupportedException("Array.getResultSet is not supported");
    }

    @Override
    public ResultSet getResultSet(long index, int count) throws SQLException {
        throw new SQLFeatureNotSupportedException("Array.getResultSet is not supported");
    }

    @Override
    public ResultSet getResultSet(long index, int count, Map<String, Class<?>> map) throws SQLException {
        throw new SQLFeatureNotSupportedException("Array.getResultSet is not supported");
    }

    @Override
    public void free() {
        // nothing to release; the elements are an in-memory list
    }

    /** Renders the PostgreSQL array literal (e.g. {@code {3.5,-4.5,NULL,77.0}}), like pgjdbc's Array. */
    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        appendLiteral(out, elements);
        return out.toString();
    }

    private static void appendLiteral(StringBuilder out, List<?> list) {
        out.append('{');
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            Object value = list.get(i);
            if (value instanceof List<?> nested) {
                appendLiteral(out, nested);
            } else {
                out.append(elementLiteral(value));
            }
        }
        out.append('}');
    }

    /** A single array element: NULL for null, quoted when empty/NULL-like or containing array metacharacters. */
    private static String elementLiteral(Object value) {
        if (value == null) {
            return "NULL";
        }
        String text = String.valueOf(value);
        boolean needsQuote = text.isEmpty() || text.equalsIgnoreCase("NULL");
        for (int i = 0; i < text.length() && !needsQuote; i++) {
            char c = text.charAt(i);
            needsQuote = c == '{' || c == '}' || c == ',' || c == '"' || c == '\\' || Character.isWhitespace(c);
        }
        if (!needsQuote) {
            return text;
        }
        StringBuilder q = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                q.append('\\');
            }
            q.append(c);
        }
        return q.append('"').toString();
    }
}
