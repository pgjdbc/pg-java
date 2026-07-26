package org.postgresql.jdbc;

import java.sql.Array;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.internal.jdbc.TextArrays;
import org.postgresql.client.jdbc.internal.JdbcArray;
import org.postgresql.client.jdbc.internal.JdbcTypes;
import org.postgresql.core.BaseConnection;

/**
 * The compat surface for pgjdbc's {@code org.postgresql.jdbc.PgArray}. In pgjdbc this is the
 * concrete {@link Array} implementation, and ported code constructs it directly from an array
 * literal it holds -- typically one it read as text, or built to bind.
 *
 * <p>The literal is decoded by the same codec that decodes the wire form of that array type, so
 * quoting, escaping, whitespace and nesting are handled once rather than by a second parser here.
 * Decoding is deferred to the first read: constructing the array must not fail, and pgjdbc's
 * constructor does not parse either.
 *
 * <p>An array whose type OID has no registered codec, and a null literal, both read as a SQL NULL
 * array -- {@link #getArray()} returns {@code null} rather than throwing, which is what pgjdbc does
 * for a null field string.
 */
public class PgArray implements Array {

    private final Connection connection;
    private final int oid;
    private final String fieldString;

    /** The decoded delegate, built on first read; null until then and for a null literal. */
    private JdbcArray delegate;

    private boolean decoded;

    /**
     * An array of the type {@code oid} carrying {@code fieldString} as its value.
     *
     * @param connection the connection whose codecs decode the literal
     * @param oid the array type's OID (not the element type's)
     * @param fieldString the array's text form, or null for a SQL NULL array
     */
    public PgArray(BaseConnection connection, int oid, String fieldString) {
        this.connection = connection;
        this.oid = oid;
        this.fieldString = fieldString;
    }

    private JdbcArray delegate() throws SQLException {
        if (!decoded) {
            decoded = true;
            delegate = fieldString == null ? null : decode();
        }
        return delegate;
    }

    private JdbcArray decode() throws SQLException {
        if (!connection.isWrapperFor(PgConnection.class)) {
            return null;
        }
        PgConnection core = connection.unwrap(PgConnection.class);
        List<?> elements = TextArrays.decode(core.codecs(), core.codecContext(), oid, fieldString);
        return elements == null ? null : new JdbcArray(elements, JdbcTypes.arrayElementOid(oid));
    }

    @Override
    public String getBaseTypeName() {
        // Answered from the OID rather than the delegate: a caller may ask before, or without, a read.
        return JdbcTypes.typeName(JdbcTypes.arrayElementOid(oid));
    }

    @Override
    public int getBaseType() {
        return JdbcTypes.sqlType(JdbcTypes.arrayElementOid(oid));
    }

    @Override
    public Object getArray() throws SQLException {
        JdbcArray array = delegate();
        return array == null ? null : array.getArray();
    }

    @Override
    public Object getArray(Map<String, Class<?>> map) throws SQLException {
        JdbcArray array = delegate();
        return array == null ? null : array.getArray(map);
    }

    @Override
    public Object getArray(long index, int count) throws SQLException {
        JdbcArray array = delegate();
        return array == null ? null : array.getArray(index, count);
    }

    @Override
    public Object getArray(long index, int count, Map<String, Class<?>> map) throws SQLException {
        JdbcArray array = delegate();
        return array == null ? null : array.getArray(index, count, map);
    }

    @Override
    public ResultSet getResultSet() throws SQLException {
        return requireValue().getResultSet();
    }

    @Override
    public ResultSet getResultSet(Map<String, Class<?>> map) throws SQLException {
        return requireValue().getResultSet(map);
    }

    @Override
    public ResultSet getResultSet(long index, int count) throws SQLException {
        return requireValue().getResultSet(index, count);
    }

    @Override
    public ResultSet getResultSet(long index, int count, Map<String, Class<?>> map) throws SQLException {
        return requireValue().getResultSet(index, count, map);
    }

    @Override
    public void free() {
        delegate = null;
        decoded = true;
    }

    /** The array's literal, exactly as given; null for a SQL NULL array, as pgjdbc reports. */
    @Override
    public String toString() {
        return fieldString;
    }

    private JdbcArray requireValue() throws SQLException {
        JdbcArray array = delegate();
        if (array == null) {
            throw new SQLException("the array has no value: " + (fieldString == null ? "SQL NULL" : "type " + oid));
        }
        return array;
    }
}
