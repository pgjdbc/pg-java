package org.postgresql.client.jdbc;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Date;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.RowId;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLXML;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.postgresql.client.core.Oids;

/**
 * A JDBC {@link CallableStatement} for PostgreSQL functions (C23.16).
 *
 * <p>PostgreSQL exposes routine outputs as result columns, so {@code {call fn(...)}} is executed as
 * {@code SELECT * FROM fn(...)} with the IN and INOUT arguments (OUT-only parameters are not part
 * of the call signature), and OUT/INOUT values are read from the single result row via the
 * {@code getXxx} accessors (the j-th registered OUT parameter maps to the j-th result column). Output accessors are read by column label too. Name-bound parameters and
 * registrations are not supported (PostgreSQL resolves call arguments positionally).
 *
 * <p>A PostgreSQL <em>procedure</em> (PG11+) cannot be selected from; it is invoked with
 * {@code CALL}. Nothing in the escape syntax says which kind of routine is being called, so the
 * {@code escapeSyntaxCallMode} connection property chooses (N3.9,
 * {@link org.postgresql.client.core.EscapeSyntaxCallMode}). Under {@code CALL} every parameter is
 * an argument, including the OUT-only ones -- the server does not evaluate those, so they are sent
 * as NULL -- and the OUT/INOUT values come back as the same single result row, in the same order,
 * so the accessors are unchanged.
 */
public final class PgCallableStatement extends PgPreparedStatement implements CallableStatement {

    private final String routineName;
    private final boolean returnForm;
    /** Whether this call is translated to {@code CALL} rather than {@code SELECT} (N3.9). */
    private final boolean useCall;

    private final TreeSet<Integer> outParameters = new TreeSet<>();
    private boolean outRowLoaded;
    private boolean outRowPresent;
    // refcursor OUT values, materialized into ResultSets at execute time (keyed by 1-based output
    // column), before the caller can commit and drop the underlying server-side cursor.
    private final Map<Integer, ResultSet> refCursorColumns = new HashMap<>();

    PgCallableStatement(PgConnection connection, String sql, int resultSetType, int resultSetConcurrency)
            throws SQLException {
        super(connection, sql, resultSetType, resultSetConcurrency, java.sql.Statement.NO_GENERATED_KEYS, null);
        this.routineName = parseRoutineName(sql);
        this.returnForm = routineName != null && isReturnForm(sql);
        this.useCall = routineName != null
                && connection.config().escapeSyntaxCallMode().usesCall(returnForm);
    }

    /** Whether the SQL is the {@code {? = call name(...)}} form, whose leading {@code ?} is the return. */
    private static boolean isReturnForm(String jdbcSql) {
        String s = jdbcSql.strip();
        if (s.startsWith("{") && s.endsWith("}")) {
            s = s.substring(1, s.length() - 1).strip();
        }
        return s.startsWith("?");
    }

    /**
     * Maps a 1-based JDBC parameter index to its placeholder index. In the return-value form the
     * escape rewrite consumes the leading {@code ?} (it is not a bind placeholder), so JDBC index 1
     * is output-only and every later index shifts down by one.
     */
    private int placeholderIndex(int parameterIndex) throws SQLException {
        if (!returnForm) {
            return parameterIndex;
        }
        if (parameterIndex == 1) {
            throw new SQLException("parameter 1 of a {? = call ...} form is the return value and cannot be set");
        }
        return parameterIndex - 1;
    }

    @Override
    void bind(int index, Object value) throws SQLException {
        super.bind(placeholderIndex(index), value);
    }

    /** Extracts the routine name from a {@code {call name(...)}} form, or null for a passthrough query. */
    private static String parseRoutineName(String jdbcSql) {
        String s = jdbcSql.strip();
        if (s.startsWith("{") && s.endsWith("}")) {
            s = s.substring(1, s.length() - 1).strip();
        }
        if (s.startsWith("?")) {
            int eq = s.indexOf('=');
            if (eq >= 0) {
                s = s.substring(eq + 1).strip();
            }
        }
        if (!s.regionMatches(true, 0, "call", 0, 4)) {
            return null;
        }
        s = s.substring(4).strip();
        int paren = s.indexOf('(');
        String name = (paren >= 0 ? s.substring(0, paren) : s).strip();
        return name.isEmpty() ? null : name;
    }

    /**
     * Executes a routine call for its effects. A call always comes back as a result row -- that is
     * how PostgreSQL returns OUT values -- so the inherited rule that a result set means the caller
     * used the wrong method does not hold here, and would reject every {@code executeUpdate} on a
     * CallableStatement. The row is kept for the {@code getXxx} accessors; the update count is 0,
     * as pgjdbc reports, because a function call updates nothing the caller can count.
     */
    @Override
    public long executeLargeUpdate() throws SQLException {
        if (routineName == null) {
            return super.executeLargeUpdate(); // passthrough: not a call, so the ordinary rule applies
        }
        execute();
        return 0;
    }

    @Override
    public int executeUpdate() throws SQLException {
        return (int) executeLargeUpdate();
    }

    @Override
    public boolean execute() throws SQLException {
        checkOpen();
        closeCurrentResult();
        updateCount = -1;
        outRowLoaded = false;
        outRowPresent = false;
        refCursorColumns.clear();
        if (routineName == null) {
            return super.execute(); // passthrough: all placeholders are IN
        }
        List<Object> args = useCall ? callProcedureArguments() : inArguments();
        String sql = useCall
                ? "CALL " + routineName + "(" + placeholders(args.size()) + ")"
                : "SELECT * FROM " + routineName + "(" + placeholders(args.size()) + ")";
        applyQueryTimeout();
        int callerFetchSize = getFetchSize();
        try {
            // The call's output is a single tuple of OUT/INOUT values; always buffer it (fetch size 0)
            // so the connection is idle right after. That lets a refcursor OUT value be materialized
            // here and now -- before the caller can commit and drop the cursor -- which is what makes
            // getObject on it return a usable ResultSet (see captureRefCursors).
            setFetchSize(0);
            boolean hasResult = consume(core.execute(sql, args));
            captureRefCursors();
            return hasResult;
        } catch (RuntimeException e) {
            throw PgSqlExceptions.wrap(e);
        } finally {
            setFetchSize(callerFetchSize);
            clearQueryTimeout();
        }
    }

    /**
     * Positions at the single output row and eagerly materializes every refcursor column into a
     * ResultSet. Done at execute time on purpose: opening the ResultSet runs {@code FETCH ALL IN} on
     * the cursor while it is still valid, so a subsequent commit that drops the cursor leaves the
     * already-buffered rows intact (this is what {@code RefCursorFetchTest} exercises).
     */
    private void captureRefCursors() throws SQLException {
        outRowLoaded = true;
        outRowPresent = currentResultSet != null && currentResultSet.next();
        if (!outRowPresent) {
            return;
        }
        for (int col = 1; col <= currentResultSet.columnCount(); col++) {
            if (currentResultSet.columnTypeOid(col) == Oids.REFCURSOR) {
                refCursorColumns.put(col, (ResultSet) currentResultSet.getObject(col));
            }
        }
    }

    /** The call argument values in order: IN and INOUT parameters; OUT-only parameters skipped. */
    private List<Object> inArguments() throws SQLException {
        return callArguments(parameterCount, placeholderOutParameters(), bound, parameters);
    }

    /**
     * The {@code CALL} argument values: every parameter in order, an unbound OUT parameter as NULL.
     * {@code CALL} requires an argument for each of the procedure's parameters, OUT ones included,
     * but does not evaluate the OUT arguments -- so NULL is the conventional filler, and it is what
     * lets the server resolve the procedure by arity. An OUT parameter that was also bound is INOUT
     * and sends its input value.
     */
    private List<Object> callProcedureArguments() throws SQLException {
        return procedureArguments(parameterCount, placeholderOutParameters(), bound, parameters);
    }

    /** @see #callProcedureArguments() */
    static List<Object> procedureArguments(
            int parameterCount, Set<Integer> outParameters, boolean[] bound, Object[] parameters) throws SQLException {
        List<Object> args = new ArrayList<>(parameterCount);
        for (int i = 1; i <= parameterCount; i++) {
            if (bound[i - 1]) {
                args.add(parameters[i - 1]);
            } else if (outParameters.contains(i)) {
                args.add(null);
            } else {
                throw new SQLException("parameter " + i + " is not set");
            }
        }
        return args;
    }

    /**
     * The registered OUT indices translated to placeholder space. Identity except in the return
     * form, where JDBC index 1 (the return) has no placeholder and later indices shift down by one.
     */
    private Set<Integer> placeholderOutParameters() {
        if (!returnForm) {
            return outParameters;
        }
        TreeSet<Integer> shifted = new TreeSet<>();
        for (int index : outParameters) {
            if (index >= 2) {
                shifted.add(index - 1);
            }
        }
        return shifted;
    }

    /**
     * Selects the argument values the routine call sends. A registered OUT parameter that was never
     * bound is OUT-only and not part of PostgreSQL's call signature; a registered parameter that was
     * also bound is INOUT, and its input value must be sent as an argument.
     */
    static List<Object> callArguments(
            int parameterCount, Set<Integer> outParameters, boolean[] bound, Object[] parameters) throws SQLException {
        List<Object> args = new ArrayList<>();
        for (int i = 1; i <= parameterCount; i++) {
            if (outParameters.contains(i) && !bound[i - 1]) {
                continue;
            }
            if (!bound[i - 1]) {
                throw new SQLException("parameter " + i + " is not set");
            }
            args.add(parameters[i - 1]);
        }
        return args;
    }

    private static String placeholders(int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            if (i > 1) {
                out.append(", ");
            }
            out.append('$').append(i);
        }
        return out.toString();
    }

    /** Positions the result cursor at the single output row on first access. */
    private PgResultSet outRow() throws SQLException {
        if (!outRowLoaded) {
            outRowLoaded = true;
            outRowPresent = currentResultSet != null && currentResultSet.next();
        }
        if (!outRowPresent) {
            throw new SQLException("the call produced no output row");
        }
        return currentResultSet;
    }

    /** Lazily built index over {@code outParameters}; null until first use, reset on registration. */
    private Map<Integer, Integer> outColumnByParameter;

    /**
     * Maps a registered OUT parameter index to its 1-based output column. Backed by a lazily built
     * map (invalidated by {@code registerOutParameter}) instead of a per-call scan: the ~40 typed
     * accessors each route through here (cleanup-001 J17).
     */
    private int outColumn(int parameterIndex) {
        if (outParameters.isEmpty()) {
            return parameterIndex;
        }
        if (outColumnByParameter == null) {
            Map<Integer, Integer> byParameter = new HashMap<>();
            int position = 1;
            for (int out : outParameters) {
                byParameter.put(out, position++);
            }
            outColumnByParameter = byParameter;
        }
        return outColumnByParameter.getOrDefault(parameterIndex, parameterIndex);
    }

    // -- OUT parameter registration (positional only). --

    @Override
    public void registerOutParameter(int parameterIndex, int sqlType) {
        outParameters.add(parameterIndex);
        outColumnByParameter = null;
    }

    @Override
    public void registerOutParameter(int parameterIndex, int sqlType, int scale) {
        outParameters.add(parameterIndex);
        outColumnByParameter = null;
    }

    @Override
    public void registerOutParameter(int parameterIndex, int sqlType, String typeName) {
        outParameters.add(parameterIndex);
        outColumnByParameter = null;
    }

    @Override
    public boolean wasNull() throws SQLException {
        return outRow().wasNull();
    }

    // -- OUT accessors by index (delegate to the captured result row). --

    @Override
    public String getString(int parameterIndex) throws SQLException {
        return outRow().getString(outColumn(parameterIndex));
    }

    @Override
    public boolean getBoolean(int parameterIndex) throws SQLException {
        return outRow().getBoolean(outColumn(parameterIndex));
    }

    @Override
    public byte getByte(int parameterIndex) throws SQLException {
        return outRow().getByte(outColumn(parameterIndex));
    }

    @Override
    public short getShort(int parameterIndex) throws SQLException {
        return outRow().getShort(outColumn(parameterIndex));
    }

    @Override
    public int getInt(int parameterIndex) throws SQLException {
        return outRow().getInt(outColumn(parameterIndex));
    }

    @Override
    public long getLong(int parameterIndex) throws SQLException {
        return outRow().getLong(outColumn(parameterIndex));
    }

    @Override
    public float getFloat(int parameterIndex) throws SQLException {
        return outRow().getFloat(outColumn(parameterIndex));
    }

    @Override
    public double getDouble(int parameterIndex) throws SQLException {
        return outRow().getDouble(outColumn(parameterIndex));
    }

    @Override
    @Deprecated
    public BigDecimal getBigDecimal(int parameterIndex, int scale) throws SQLException {
        return outRow().getBigDecimal(outColumn(parameterIndex), scale);
    }

    @Override
    public BigDecimal getBigDecimal(int parameterIndex) throws SQLException {
        return outRow().getBigDecimal(outColumn(parameterIndex));
    }

    @Override
    public byte[] getBytes(int parameterIndex) throws SQLException {
        return outRow().getBytes(outColumn(parameterIndex));
    }

    @Override
    public Date getDate(int parameterIndex) throws SQLException {
        return outRow().getDate(outColumn(parameterIndex));
    }

    @Override
    public Date getDate(int parameterIndex, Calendar cal) throws SQLException {
        return outRow().getDate(outColumn(parameterIndex), cal);
    }

    @Override
    public Time getTime(int parameterIndex) throws SQLException {
        return outRow().getTime(outColumn(parameterIndex));
    }

    @Override
    public Time getTime(int parameterIndex, Calendar cal) throws SQLException {
        return outRow().getTime(outColumn(parameterIndex), cal);
    }

    @Override
    public Timestamp getTimestamp(int parameterIndex) throws SQLException {
        return outRow().getTimestamp(outColumn(parameterIndex));
    }

    @Override
    public Timestamp getTimestamp(int parameterIndex, Calendar cal) throws SQLException {
        return outRow().getTimestamp(outColumn(parameterIndex), cal);
    }

    @Override
    public Object getObject(int parameterIndex) throws SQLException {
        int column = outColumn(parameterIndex);
        ResultSet refCursor = refCursorColumns.get(column);
        return refCursor != null ? refCursor : outRow().getObject(column);
    }

    @Override
    public Object getObject(int parameterIndex, Map<String, Class<?>> map) throws SQLException {
        int column = outColumn(parameterIndex);
        ResultSet refCursor = refCursorColumns.get(column);
        return refCursor != null ? refCursor : outRow().getObject(column, map);
    }

    @Override
    public <T> T getObject(int parameterIndex, Class<T> type) throws SQLException {
        int column = outColumn(parameterIndex);
        ResultSet refCursor = refCursorColumns.get(column);
        if (refCursor == null) {
            return outRow().getObject(column, type);
        }
        // A refcursor is a ResultSet; any other requested type (e.g. ResultSetMetaData) is an
        // unsupported conversion and must surface as a SQLException, not a raw ClassCastException.
        if (type.isInstance(refCursor)) {
            return type.cast(refCursor);
        }
        throw new SQLException("cannot convert a refcursor ResultSet to " + type.getName());
    }

    @Override
    public Ref getRef(int parameterIndex) throws SQLException {
        return outRow().getRef(outColumn(parameterIndex));
    }

    @Override
    public Blob getBlob(int parameterIndex) throws SQLException {
        return outRow().getBlob(outColumn(parameterIndex));
    }

    @Override
    public Clob getClob(int parameterIndex) throws SQLException {
        return outRow().getClob(outColumn(parameterIndex));
    }

    @Override
    public NClob getNClob(int parameterIndex) throws SQLException {
        return outRow().getNClob(outColumn(parameterIndex));
    }

    @Override
    public Array getArray(int parameterIndex) throws SQLException {
        return outRow().getArray(outColumn(parameterIndex));
    }

    @Override
    public URL getURL(int parameterIndex) throws SQLException {
        return outRow().getURL(outColumn(parameterIndex));
    }

    @Override
    public RowId getRowId(int parameterIndex) throws SQLException {
        return outRow().getRowId(outColumn(parameterIndex));
    }

    @Override
    public SQLXML getSQLXML(int parameterIndex) throws SQLException {
        return outRow().getSQLXML(outColumn(parameterIndex));
    }

    @Override
    public String getNString(int parameterIndex) throws SQLException {
        return outRow().getNString(outColumn(parameterIndex));
    }

    @Override
    public Reader getNCharacterStream(int parameterIndex) throws SQLException {
        return outRow().getNCharacterStream(outColumn(parameterIndex));
    }

    @Override
    public Reader getCharacterStream(int parameterIndex) throws SQLException {
        return outRow().getCharacterStream(outColumn(parameterIndex));
    }

    // -- OUT accessors by name (treated as a result-column label). --

    @Override
    public String getString(String parameterName) throws SQLException {
        return outRow().getString(parameterName);
    }

    @Override
    public boolean getBoolean(String parameterName) throws SQLException {
        return outRow().getBoolean(parameterName);
    }

    @Override
    public byte getByte(String parameterName) throws SQLException {
        return outRow().getByte(parameterName);
    }

    @Override
    public short getShort(String parameterName) throws SQLException {
        return outRow().getShort(parameterName);
    }

    @Override
    public int getInt(String parameterName) throws SQLException {
        return outRow().getInt(parameterName);
    }

    @Override
    public long getLong(String parameterName) throws SQLException {
        return outRow().getLong(parameterName);
    }

    @Override
    public float getFloat(String parameterName) throws SQLException {
        return outRow().getFloat(parameterName);
    }

    @Override
    public double getDouble(String parameterName) throws SQLException {
        return outRow().getDouble(parameterName);
    }

    @Override
    public BigDecimal getBigDecimal(String parameterName) throws SQLException {
        return outRow().getBigDecimal(parameterName);
    }

    @Override
    public byte[] getBytes(String parameterName) throws SQLException {
        return outRow().getBytes(parameterName);
    }

    @Override
    public Date getDate(String parameterName) throws SQLException {
        return outRow().getDate(parameterName);
    }

    @Override
    public Date getDate(String parameterName, Calendar cal) throws SQLException {
        return outRow().getDate(parameterName, cal);
    }

    @Override
    public Time getTime(String parameterName) throws SQLException {
        return outRow().getTime(parameterName);
    }

    @Override
    public Time getTime(String parameterName, Calendar cal) throws SQLException {
        return outRow().getTime(parameterName, cal);
    }

    @Override
    public Timestamp getTimestamp(String parameterName) throws SQLException {
        return outRow().getTimestamp(parameterName);
    }

    @Override
    public Timestamp getTimestamp(String parameterName, Calendar cal) throws SQLException {
        return outRow().getTimestamp(parameterName, cal);
    }

    @Override
    public Object getObject(String parameterName) throws SQLException {
        int column = outRow().findColumn(parameterName);
        ResultSet refCursor = refCursorColumns.get(column);
        return refCursor != null ? refCursor : outRow().getObject(column);
    }

    @Override
    public Object getObject(String parameterName, Map<String, Class<?>> map) throws SQLException {
        return outRow().getObject(parameterName, map);
    }

    @Override
    public <T> T getObject(String parameterName, Class<T> type) throws SQLException {
        return outRow().getObject(parameterName, type);
    }

    @Override
    public Ref getRef(String parameterName) throws SQLException {
        return outRow().getRef(parameterName);
    }

    @Override
    public Blob getBlob(String parameterName) throws SQLException {
        return outRow().getBlob(parameterName);
    }

    @Override
    public Clob getClob(String parameterName) throws SQLException {
        return outRow().getClob(parameterName);
    }

    @Override
    public NClob getNClob(String parameterName) throws SQLException {
        return outRow().getNClob(parameterName);
    }

    @Override
    public Array getArray(String parameterName) throws SQLException {
        return outRow().getArray(parameterName);
    }

    @Override
    public URL getURL(String parameterName) throws SQLException {
        return outRow().getURL(parameterName);
    }

    @Override
    public RowId getRowId(String parameterName) throws SQLException {
        return outRow().getRowId(parameterName);
    }

    @Override
    public SQLXML getSQLXML(String parameterName) throws SQLException {
        return outRow().getSQLXML(parameterName);
    }

    @Override
    public String getNString(String parameterName) throws SQLException {
        return outRow().getNString(parameterName);
    }

    @Override
    public Reader getNCharacterStream(String parameterName) throws SQLException {
        return outRow().getNCharacterStream(parameterName);
    }

    @Override
    public Reader getCharacterStream(String parameterName) throws SQLException {
        return outRow().getCharacterStream(parameterName);
    }

    // -- Name-bound registration and setters are not supported (positional only). --

    private static SQLException namedNotSupported() {
        return new SQLFeatureNotSupportedException(
                "name-bound callable parameters are not supported; PostgreSQL resolves call arguments positionally");
    }

    @Override
    public void registerOutParameter(String parameterName, int sqlType) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void registerOutParameter(String parameterName, int sqlType, int scale) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void registerOutParameter(String parameterName, int sqlType, String typeName) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setURL(String parameterName, URL val) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNull(String parameterName, int sqlType) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNull(String parameterName, int sqlType, String typeName) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBoolean(String parameterName, boolean x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setByte(String parameterName, byte x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setShort(String parameterName, short x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setInt(String parameterName, int x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setLong(String parameterName, long x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setFloat(String parameterName, float x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setDouble(String parameterName, double x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBigDecimal(String parameterName, BigDecimal x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setString(String parameterName, String x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBytes(String parameterName, byte[] x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setDate(String parameterName, Date x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setDate(String parameterName, Date x, Calendar cal) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setTime(String parameterName, Time x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setTime(String parameterName, Time x, Calendar cal) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setTimestamp(String parameterName, Timestamp x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setTimestamp(String parameterName, Timestamp x, Calendar cal) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setAsciiStream(String parameterName, InputStream x, int length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setAsciiStream(String parameterName, InputStream x, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setAsciiStream(String parameterName, InputStream x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBinaryStream(String parameterName, InputStream x, int length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBinaryStream(String parameterName, InputStream x, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBinaryStream(String parameterName, InputStream x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setCharacterStream(String parameterName, Reader reader, int length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setCharacterStream(String parameterName, Reader reader, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setCharacterStream(String parameterName, Reader reader) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNCharacterStream(String parameterName, Reader value, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNCharacterStream(String parameterName, Reader value) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setObject(String parameterName, Object x, int targetSqlType, int scale) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setObject(String parameterName, Object x, int targetSqlType) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setObject(String parameterName, Object x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setRowId(String parameterName, RowId x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNString(String parameterName, String value) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNClob(String parameterName, NClob value) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNClob(String parameterName, Reader reader, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setNClob(String parameterName, Reader reader) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setClob(String parameterName, Clob x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setClob(String parameterName, Reader reader, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setClob(String parameterName, Reader reader) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBlob(String parameterName, Blob x) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBlob(String parameterName, InputStream inputStream, long length) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setBlob(String parameterName, InputStream inputStream) throws SQLException {
        throw namedNotSupported();
    }

    @Override
    public void setSQLXML(String parameterName, SQLXML xmlObject) throws SQLException {
        throw namedNotSupported();
    }
}
