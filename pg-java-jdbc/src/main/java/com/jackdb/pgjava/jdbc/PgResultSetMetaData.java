package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.ColumnMetadata;
import com.jackdb.pgjava.core.RowMetadata;
import com.jackdb.pgjava.protocol.Oids;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;

/**
 * {@link ResultSetMetaData} over a core {@link RowMetadata} (C23.7).
 *
 * <p>Per-column type facts (JDBC type code, type name, class name, precision/scale, signedness)
 * come from {@link PgTypes}. Table/schema/catalog identification is not resolved (the core column
 * descriptor does not carry table OIDs in the first cut), so those report empty strings.
 */
final class PgResultSetMetaData implements ResultSetMetaData {

    private final RowMetadata metadata;

    PgResultSetMetaData(RowMetadata metadata) {
        this.metadata = metadata;
    }

    private ColumnMetadata column(int column) throws SQLException {
        if (column < 1 || column > metadata.columnCount()) {
            throw new SQLException("column index out of range: " + column);
        }
        return metadata.column(column);
    }

    @Override
    public int getColumnCount() {
        return metadata.columnCount();
    }

    @Override
    public String getColumnName(int column) throws SQLException {
        return column(column).name();
    }

    @Override
    public String getColumnLabel(int column) throws SQLException {
        return column(column).name();
    }

    @Override
    public int getColumnType(int column) throws SQLException {
        return PgTypes.sqlType(column(column).typeOid());
    }

    @Override
    public String getColumnTypeName(int column) throws SQLException {
        return PgTypes.typeName(column(column).typeOid());
    }

    @Override
    public String getColumnClassName(int column) throws SQLException {
        return PgTypes.className(column(column).typeOid());
    }

    @Override
    public int getPrecision(int column) throws SQLException {
        ColumnMetadata c = column(column);
        return PgTypes.precision(c.typeOid(), c.typeModifier());
    }

    @Override
    public int getScale(int column) throws SQLException {
        ColumnMetadata c = column(column);
        return PgTypes.scale(c.typeOid(), c.typeModifier());
    }

    @Override
    public boolean isSigned(int column) throws SQLException {
        return PgTypes.isSigned(column(column).typeOid());
    }

    @Override
    public int getColumnDisplaySize(int column) throws SQLException {
        int precision = getPrecision(column);
        return precision > 0 ? precision : 0;
    }

    @Override
    public boolean isAutoIncrement(int column) throws SQLException {
        column(column);
        return false;
    }

    @Override
    public boolean isCaseSensitive(int column) throws SQLException {
        int oid = column(column).typeOid();
        return oid == Oids.TEXT || oid == Oids.VARCHAR || oid == Oids.BPCHAR || oid == Oids.NAME || oid == Oids.CHAR;
    }

    @Override
    public boolean isSearchable(int column) throws SQLException {
        column(column);
        return true;
    }

    @Override
    public boolean isCurrency(int column) throws SQLException {
        return column(column).typeOid() == Oids.MONEY;
    }

    @Override
    public int isNullable(int column) throws SQLException {
        column(column);
        return columnNullableUnknown;
    }

    @Override
    public boolean isReadOnly(int column) throws SQLException {
        column(column);
        return false;
    }

    @Override
    public boolean isWritable(int column) throws SQLException {
        column(column);
        return true;
    }

    @Override
    public boolean isDefinitelyWritable(int column) throws SQLException {
        column(column);
        return false;
    }

    @Override
    public String getCatalogName(int column) throws SQLException {
        column(column);
        return "";
    }

    @Override
    public String getSchemaName(int column) throws SQLException {
        column(column);
        return "";
    }

    @Override
    public String getTableName(int column) throws SQLException {
        column(column);
        return "";
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
