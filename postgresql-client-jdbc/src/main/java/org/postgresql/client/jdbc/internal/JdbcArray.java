package org.postgresql.client.jdbc.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.postgresql.client.core.Oids;

/**
 * A JDBC {@link Array} over a core array value (C23.16 slice / type-system integration). The core
 * array codec decodes a PostgreSQL array to a (possibly nested) {@link List}; this adapts it to
 * {@code java.sql.Array}, exposing the element type from {@link JdbcTypes} and materializing the
 * elements as a Java array (nested arrays for multi-dimensional values).
 */
public final class JdbcArray implements Array {

    private final List<?> elements;
    private final int elementOid;

    public JdbcArray(@Nullable List<?> elements, int elementOid) {
        this.elements = elements;
        this.elementOid = elementOid;
    }

    /** The backing (possibly nested) element list, or null for a SQL NULL array (createArrayOf(type, null)). */
    public List<?> elements() {
        return elements;
    }

    /** The declared element type OID, for typing a bind whose elements cannot infer one. */
    public int elementOid() {
        return elementOid;
    }

    /**
     * Converts a (possibly nested) Java array into the nested-list form arrays bind as, via reflection so
     * primitive arrays ({@code int[]}, {@code boolean[]}, {@code int[][]}, ...) are accepted alongside
     * {@code Object[]}. A {@code byte[]} is the scalar value of a {@code bytea} element, so it is kept whole
     * rather than recursed into when {@code elementOid} is {@code bytea}.
     */
    public static List<Object> toList(Object array, int elementOid) {
        int length = java.lang.reflect.Array.getLength(array);
        List<Object> out = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            Object element = java.lang.reflect.Array.get(array, i);
            boolean nested = element != null
                    && element.getClass().isArray()
                    && !(elementOid == Oids.BYTEA && element instanceof byte[]);
            out.add(nested ? toList(element, elementOid) : element);
        }
        return out;
    }

    @Override
    public String getBaseTypeName() {
        return JdbcTypes.typeName(elementOid);
    }

    @Override
    public int getBaseType() {
        return JdbcTypes.sqlType(elementOid);
    }

    @Override
    public Object getArray() {
        return elements == null ? null : toArray(elements, elementOid);
    }

    @Override
    public Object getArray(Map<String, Class<?>> map) {
        return getArray();
    }

    @Override
    public Object getArray(long index, int count) throws SQLException {
        return toArray(slice(index, count), elementOid);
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

    /**
     * Materializes a (possibly nested) list to a typed Java array, matching pgjdbc: a {@code text[]}
     * yields {@code String[]}, an {@code int4[]} yields {@code Integer[]}, and a multi-dimensional array
     * yields the corresponding nested array type. The component type is the runtime class of the first
     * non-null element, falling back to the element type's mapped class for an empty or all-null array.
     */
    private static Object toArray(List<?> list, int elementOid) {
        boolean nested = false;
        for (Object value : list) {
            if (value instanceof List) {
                nested = true;
                break;
            }
        }
        if (nested) {
            Object[] rows = new Object[list.size()];
            Class<?> component = Object[].class;
            for (int i = 0; i < list.size(); i++) {
                Object value = list.get(i);
                Object row = value instanceof List<?> inner ? toArray(inner, elementOid) : value;
                rows[i] = row;
                if (row != null) {
                    component = row.getClass();
                }
            }
            Object out = java.lang.reflect.Array.newInstance(component, rows.length);
            System.arraycopy(rows, 0, out, 0, rows.length);
            return out;
        }
        Class<?> component = componentType(list, elementOid);
        Object out = java.lang.reflect.Array.newInstance(component, list.size());
        for (int i = 0; i < list.size(); i++) {
            java.lang.reflect.Array.set(out, i, list.get(i));
        }
        return out;
    }

    /** The Java component class for a leaf array: the first non-null element's class, else the OID's. */
    private static Class<?> componentType(List<?> list, int elementOid) {
        for (Object value : list) {
            if (value != null) {
                return value.getClass();
            }
        }
        try {
            return Class.forName(JdbcTypes.className(elementOid));
        } catch (ClassNotFoundException e) {
            return Object.class;
        }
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
