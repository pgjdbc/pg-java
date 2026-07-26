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

    /** Builds the {@link #getResultSet()} view, or null when this array cannot produce one. */
    private final ResultSetFactory resultSets;

    public JdbcArray(@Nullable List<?> elements, int elementOid) {
        this(elements, elementOid, null);
    }

    public JdbcArray(@Nullable List<?> elements, int elementOid, @Nullable ResultSetFactory resultSets) {
        this.elements = elements;
        this.elementOid = elementOid;
        this.resultSets = resultSets;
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
     * The JDBC form of a decoded element. The codecs decode the temporal types to {@code java.time}
     * values, but a JDBC array's elements follow the same mapping {@code getObject} does (JDBC
     * Appendix B), so a {@code date[]} yields {@link java.sql.Date} and not {@link java.time.LocalDate}
     * -- ported code casts the returned array to {@code Timestamp[]} and friends.
     */
    private static Object toJdbcElement(Object value) {
        if (value instanceof java.time.LocalDate date) {
            return java.sql.Date.valueOf(date);
        }
        if (value instanceof java.time.LocalTime time) {
            return java.sql.Time.valueOf(time);
        }
        if (value instanceof java.time.OffsetTime time) {
            return java.sql.Time.valueOf(time.toLocalTime());
        }
        if (value instanceof java.time.LocalDateTime timestamp) {
            return java.sql.Timestamp.valueOf(timestamp);
        }
        if (value instanceof java.time.OffsetDateTime timestamp) {
            return java.sql.Timestamp.from(timestamp.toInstant());
        }
        return value;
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
        List<Object> jdbc = new java.util.ArrayList<>(list.size());
        for (Object value : list) {
            jdbc.add(toJdbcElement(value));
        }
        Class<?> component = componentType(jdbc, elementOid);
        Object out = java.lang.reflect.Array.newInstance(component, jdbc.size());
        for (int i = 0; i < jdbc.size(); i++) {
            java.lang.reflect.Array.set(out, i, jdbc.get(i));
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

    /**
     * Builds the two-column result set {@link Array#getResultSet()} specifies. Supplied by the JDBC
     * layer, which owns the in-memory result-set machinery; an array built without one (the compat
     * layer constructs arrays directly from a literal) reports the method as unsupported rather than
     * pretending.
     */
    @FunctionalInterface
    public interface ResultSetFactory {
        ResultSet of(List<?> elements, int elementOid, long firstIndex);
    }

    @Override
    public ResultSet getResultSet() throws SQLException {
        return getResultSet(1, Integer.MAX_VALUE);
    }

    @Override
    public ResultSet getResultSet(Map<String, Class<?>> map) throws SQLException {
        return getResultSet(1, Integer.MAX_VALUE, map);
    }

    @Override
    public ResultSet getResultSet(long index, int count) throws SQLException {
        if (resultSets == null) {
            throw new SQLFeatureNotSupportedException("Array.getResultSet is not supported");
        }
        return resultSets.of(window(index, count), elementOid, index);
    }

    @Override
    public ResultSet getResultSet(long index, int count, Map<String, Class<?>> map) throws SQLException {
        // The type map selects Java classes per SQL type name; the elements are already decoded, so
        // there is nothing left for it to influence. pgjdbc ignores it here too.
        return getResultSet(index, count);
    }

    /**
     * The {@code count} elements starting at the 1-based {@code index}, clamped to what the array
     * actually holds -- JDBC allows asking for more than there are.
     */
    private List<?> window(long index, int count) throws SQLException {
        if (elements == null) {
            throw new SQLException("the array is SQL NULL, so it has no elements to iterate");
        }
        if (index < 1) {
            throw new SQLException("array index must be 1 or greater, got " + index);
        }
        if (count < 0) {
            throw new SQLException("array element count must not be negative, got " + count);
        }
        int from = (int) Math.min(index - 1, elements.size());
        int to = (int) Math.min((long) from + count, elements.size());
        return elements.subList(from, to);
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
