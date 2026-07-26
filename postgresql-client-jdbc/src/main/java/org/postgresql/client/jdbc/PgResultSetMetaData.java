package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.HashMap;
import java.util.Map;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.Oids;
import org.postgresql.client.core.PgComposite;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.core.codec.Codec;
import org.postgresql.client.core.codec.CodecRegistry;
import org.postgresql.client.jdbc.internal.JdbcTypes;

/**
 * {@link ResultSetMetaData} over a core {@link RowMetadata} (C23.7, C23.16).
 *
 * <p>Per-column type facts (JDBC type code, type name, class name, precision/scale, signedness)
 * come from {@link JdbcTypes}. A column that is a direct table reference carries its source table OID
 * and {@code attnum}; columns that are expressions, literals, or aggregates carry 0 and are reported
 * read-only. Table and schema names are resolved lazily against {@code pg_catalog} (one round trip,
 * cached) the first time they are requested; if the connection is unavailable they report empty.
 */
final class PgResultSetMetaData implements ResultSetMetaData {

    private final RowMetadata metadata;
    private final Statement statement;
    /** tableOid -> {schemaName, tableName}, populated lazily. A null value marks an unresolvable OID. */
    private Map<Integer, String[]> tableNames;

    /** (tableOid, attnum) -> the source column's declaration, populated lazily; null marks a miss. */
    private Map<Long, CatalogLookups.SourceColumn> sourceColumns;

    /** Catalog descriptions for OIDs outside the static table; a null value marks a miss. */
    private Map<Integer, CatalogLookups.CatalogType> catalogTypes;

    PgResultSetMetaData(RowMetadata metadata, Statement statement) {
        this.metadata = metadata;
        this.statement = statement;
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
        int oid = column(column).typeOid();
        int sqlType = JdbcTypes.sqlType(oid);
        if (sqlType != Types.OTHER) {
            return sqlType;
        }
        // A type the static table does not know may still be one JDBC has a code for: a composite is
        // a STRUCT and a user-defined array is an ARRAY. Neither is distinguishable from the OID
        // alone, so the catalog decides.
        CatalogLookups.CatalogType type = catalogType(oid);
        if (type == null) {
            return Types.OTHER;
        }
        if (type.isArray()) {
            return Types.ARRAY;
        }
        return type.typtype() == 'c' ? Types.STRUCT : Types.OTHER;
    }

    @Override
    public String getColumnTypeName(int column) throws SQLException {
        ColumnMetadata c = column(column);
        int oid = c.typeOid();
        String serial = serialTypeName(oid, c);
        if (serial != null) {
            return serial;
        }
        String name = JdbcTypes.typeName(oid);
        if ("unknown".equals(name)) {
            // An OID the static table does not know may still have a per-connection codec (a
            // dynamically-resolved extension type such as hstore); report the name it declares.
            Codec<?> codec = registeredCodec(oid);
            if (codec != null && codec.typeName() != null) {
                return codec.typeName();
            }
            // Not registered either: read the name from the catalog, so a composite column whose
            // rows have never been decoded still reports what it is.
            CatalogLookups.CatalogType type = catalogType(oid);
            if (type != null) {
                return type.name();
            }
        }
        return name;
    }

    @Override
    public String getColumnClassName(int column) throws SQLException {
        int oid = column(column).typeOid();
        if ("unknown".equals(JdbcTypes.typeName(oid))) {
            // Same as getColumnTypeName: a per-connection codec decodes this OID to its Java type,
            // so the class name getObject callers should expect is the codec's, not String.
            Codec<?> codec = registeredCodec(oid);
            if (codec != null) {
                // A composite reaches the caller as java.sql.Struct (PgResultSet converts it), so
                // that is the class getObject manufactures, not the core carrier type.
                return codec.javaType() == PgComposite.class
                        ? java.sql.Struct.class.getName()
                        : codec.javaType().getName();
            }
            CatalogLookups.CatalogType type = catalogType(oid);
            if (type != null && type.typtype() == 'c') {
                return java.sql.Struct.class.getName();
            }
        }
        return JdbcTypes.className(oid);
    }

    /**
     * The {@code serial} spelling of an integer column that is filled from a sequence, or null when
     * the column is an ordinary integer.
     *
     * <p>PostgreSQL has no serial type -- {@code serial} is DDL shorthand that creates an
     * {@code int4} plus a sequence, and the catalog only ever reports {@code int4}. Reporting the
     * shorthand back is what pgjdbc does and what tooling that round-trips a schema expects, since
     * {@code serial} is what a user would write to recreate the column. Identity columns report the
     * same, having the same shape from JDBC's point of view.
     */
    private String serialTypeName(int oid, ColumnMetadata c) {
        if (oid != Oids.INT2 && oid != Oids.INT4 && oid != Oids.INT8) {
            return null;
        }
        if (!isSequenceBacked(c)) {
            return null;
        }
        return oid == Oids.INT2 ? "smallserial" : oid == Oids.INT4 ? "serial" : "bigserial";
    }

    /**
     * The catalog's description of an OID the static type table does not know, read on first ask and
     * cached per metadata instance -- misses included, so an unknown OID costs one query rather than
     * one per metadata call.
     *
     * <p>This reads {@code pg_type} rather than calling {@code resolveType}, which would also
     * register a codec and so change how subsequent values of that type decode. Describing a column
     * must not alter how it reads.
     */
    private CatalogLookups.CatalogType catalogType(int oid) {
        if (statement == null) {
            return null;
        }
        if (catalogTypes == null) {
            catalogTypes = new HashMap<>();
        } else if (catalogTypes.containsKey(oid)) {
            return catalogTypes.get(oid);
        }
        CatalogLookups.CatalogType resolved = null;
        try {
            Connection connection = statement.getConnection();
            if (connection != null && !connection.isClosed()) {
                resolved = CatalogLookups.catalogType(connection, oid);
            }
        } catch (SQLException e) {
            // Best effort: an unreachable catalog leaves the type undescribed, which the callers
            // report as the generic shape rather than turning a metadata read into a failure.
            resolved = null;
        }
        catalogTypes.put(oid, resolved);
        return resolved;
    }

    /** The connection-registered codec for an OID, or null (no statement, or only the fallback). */
    private Codec<?> registeredCodec(int oid) {
        if (!(statement instanceof PgStatement pg)) {
            return null;
        }
        CodecRegistry registry = pg.core.codecs();
        return registry.hasOid(oid) ? registry.forOid(oid) : null;
    }

    @Override
    public int getPrecision(int column) throws SQLException {
        ColumnMetadata c = column(column);
        return JdbcTypes.precision(c.typeOid(), c.typeModifier());
    }

    @Override
    public int getScale(int column) throws SQLException {
        ColumnMetadata c = column(column);
        return JdbcTypes.scale(c.typeOid(), c.typeModifier());
    }

    @Override
    public boolean isSigned(int column) throws SQLException {
        return JdbcTypes.isSigned(column(column).typeOid());
    }

    @Override
    public int getColumnDisplaySize(int column) throws SQLException {
        ColumnMetadata c = column(column);
        return JdbcTypes.displaySize(c.typeOid(), c.typeModifier());
    }

    @Override
    public boolean isAutoIncrement(int column) throws SQLException {
        return isSequenceBacked(column(column));
    }

    /**
     * The declaration of a column's source in the catalog, or null when there is none to read: an
     * expression, literal or aggregate has no source column, and neither does a column read through
     * a connection that can no longer reach the catalog. Resolved on first ask and cached per
     * metadata instance, like the table names.
     */
    private CatalogLookups.SourceColumn sourceColumn(ColumnMetadata c) {
        if (c.tableOid() == 0 || c.columnAttributeNumber() <= 0 || statement == null) {
            return null;
        }
        long key = ((long) c.tableOid() << 32) | (c.columnAttributeNumber() & 0xFFFFFFFFL);
        if (sourceColumns == null) {
            sourceColumns = new HashMap<>();
        } else if (sourceColumns.containsKey(key)) {
            return sourceColumns.get(key);
        }
        CatalogLookups.SourceColumn resolved = lookupSourceColumn(c);
        sourceColumns.put(key, resolved);
        return resolved;
    }

    private CatalogLookups.SourceColumn lookupSourceColumn(ColumnMetadata c) {
        try {
            Connection connection = statement.getConnection();
            if (connection == null || connection.isClosed()) {
                return null;
            }
            boolean supportsIdentity = !(connection instanceof PgConnection pg)
                    || pg.core().capabilities().serverVersion().atLeastMajor(10);
            return CatalogLookups.sourceColumn(connection, c.tableOid(), c.columnAttributeNumber(), supportsIdentity);
        } catch (SQLException e) {
            // Best effort, exactly as the table-name lookup: a closed or aborted connection leaves
            // the column's declaration unread, which the callers report as "unknown" rather than
            // asserting anything about it.
            return null;
        }
    }

    private boolean isSequenceBacked(ColumnMetadata c) {
        CatalogLookups.SourceColumn source = sourceColumn(c);
        return source != null && source.sequenceBacked();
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
        CatalogLookups.SourceColumn source = sourceColumn(column(column));
        if (source == null) {
            // No source column to ask: an expression, literal or aggregate. Its nullability depends
            // on the expression, which the server does not describe, so it is genuinely unknown.
            return columnNullableUnknown;
        }
        return source.notNull() ? columnNoNulls : columnNullable;
    }

    @Override
    public boolean isReadOnly(int column) throws SQLException {
        // A column that is not a direct table reference (expression, literal, aggregate) is read-only.
        return column(column).tableOid() == 0;
    }

    @Override
    public boolean isWritable(int column) throws SQLException {
        return !isReadOnly(column);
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
        String[] names = resolveTable(column(column).tableOid());
        return names == null ? "" : names[0];
    }

    @Override
    public String getTableName(int column) throws SQLException {
        String[] names = resolveTable(column(column).tableOid());
        return names == null ? "" : names[1];
    }

    /**
     * Resolve a table OID to its {@code {schema, table}} names via {@code pg_catalog}, caching the
     * result (including misses). Returns null when the OID is 0 (no table), when no connection is
     * available, or when the lookup fails.
     */
    private String[] resolveTable(int tableOid) {
        if (tableOid == 0 || statement == null) {
            return null;
        }
        if (tableNames == null) {
            tableNames = new HashMap<>();
        } else if (tableNames.containsKey(tableOid)) {
            return tableNames.get(tableOid);
        }
        String[] names = lookupTable(tableOid);
        tableNames.put(tableOid, names);
        return names;
    }

    private String[] lookupTable(int tableOid) {
        try {
            Connection connection = statement.getConnection();
            if (connection == null || connection.isClosed()) {
                return null;
            }
            return CatalogLookups.tableName(connection, tableOid);
        } catch (SQLException e) {
            // Best effort: a closed/broken connection or a transaction in an aborted state simply
            // leaves the table identity unresolved.
            return null;
        }
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        // Expose the core column metadata (type OIDs, modifiers) to layers above; the compat
        // driver uses this to resolve dynamically-assigned type OIDs through the catalog.
        if (iface == RowMetadata.class) {
            return iface.cast(metadata);
        }
        throw new SQLException("not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this) || iface == RowMetadata.class;
    }
}
