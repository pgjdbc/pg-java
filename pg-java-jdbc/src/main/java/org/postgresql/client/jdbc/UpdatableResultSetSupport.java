package org.postgresql.client.jdbc;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import org.postgresql.client.core.RowMetadata;

/**
 * The updatable-result-set engine (C23.16) behind {@link PgResultSet#updateRow()},
 * {@code insertRow()}, and {@code deleteRow()}: identifying the single base table a result set is
 * drawn from, resolving its column names and primary key from {@code pg_catalog}
 * ({@link #resolve}), generating the parameterized {@code UPDATE}/{@code INSERT}/{@code DELETE}
 * SQL, and running it ({@link #executeDml}). The cursor/row state (pending updates, insert-row
 * mode, row flags) stays in {@link PgResultSet}.
 *
 * <p>All identifiers are double-quoted (with embedded quotes doubled) so column and table names that
 * collide with keywords or contain unusual characters are handled. No value interpolation happens
 * here; every value is a bind parameter.
 */
final class UpdatableResultSetSupport {

    private UpdatableResultSetSupport() {}

    /** Resolved updatability facts for a result set's single base table. */
    static final class Updatability {
        private final String table; // schema-qualified, quoted
        private final String[] columnNames; // 1-based; null for non-table-backed columns
        final int[] keyColumns; // result column indices forming the primary key

        Updatability(String table, String[] columnNames, int[] keyColumns) {
            this.table = table;
            this.columnNames = columnNames;
            this.keyColumns = keyColumns;
        }

        String table() {
            return table;
        }

        String columnName(int columnIndex) throws SQLException {
            String name = columnNames[columnIndex];
            if (name == null) {
                throw new SQLException("column " + columnIndex + " is not an updatable table column");
            }
            return name;
        }

        List<String> keyColumnNames() throws SQLException {
            List<String> names = new ArrayList<>(keyColumns.length);
            for (int column : keyColumns) {
                names.add(columnName(column));
            }
            return names;
        }
    }

    /**
     * Resolves the base table, its key columns, and per-result-column base names for an updatable
     * result set over {@code metadata}, or throws the not-updatable reason.
     */
    static Updatability resolve(Connection connection, RowMetadata metadata) throws SQLException {
        int baseOid = baseTableOid(metadata)
                .orElseThrow(() -> new SQLFeatureNotSupportedException("result set is not updatable"));
        String[] table = CatalogLookups.tableName(connection, baseOid);
        if (table == null) {
            throw new SQLFeatureNotSupportedException("result set is not updatable");
        }
        Map<Integer, String> attNames = new HashMap<>();
        Set<Integer> primaryKey = new LinkedHashSet<>();
        lookupColumns(connection, baseOid, attNames, primaryKey);
        if (primaryKey.isEmpty()) {
            throw new SQLFeatureNotSupportedException("result set is not updatable: table has no primary key");
        }
        // Map result columns to underlying table column names, and locate the key columns.
        String[] columnNames = new String[metadata.columnCount() + 1];
        Map<Integer, Integer> attnumToColumn = new HashMap<>();
        for (int i = 1; i <= metadata.columnCount(); i++) {
            int tableOid = metadata.column(i).tableOid();
            int attnum = metadata.column(i).columnAttributeNumber();
            if (tableOid == baseOid && attnum > 0) {
                columnNames[i] = attNames.get(attnum);
                attnumToColumn.putIfAbsent(attnum, i);
            }
        }
        int[] keyColumns = new int[primaryKey.size()];
        int k = 0;
        for (int attnum : primaryKey) {
            Integer column = attnumToColumn.get(attnum);
            if (column == null) {
                throw new SQLFeatureNotSupportedException(
                        "result set is not updatable: a primary key column is not in the result");
            }
            keyColumns[k++] = column;
        }
        return new Updatability(qualifiedName(table[0], table[1]), columnNames, keyColumns);
    }

    /** Loads the base table's attribute names and primary-key attnums from {@code pg_catalog}. */
    private static void lookupColumns(
            Connection connection, int tableOid, Map<Integer, String> attNames, Set<Integer> primaryKey)
            throws SQLException {
        String sql = "SELECT a.attnum, a.attname,"
                + " COALESCE(i.indisprimary, false) AS is_pk"
                + " FROM pg_catalog.pg_attribute a"
                + " LEFT JOIN pg_catalog.pg_index i"
                + "   ON i.indrelid = a.attrelid AND i.indisprimary AND a.attnum = ANY(i.indkey)"
                + " WHERE a.attrelid = ? AND a.attnum > 0 AND NOT a.attisdropped"
                + " ORDER BY a.attnum";
        try (java.sql.PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, tableOid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int attnum = rs.getInt(1);
                    attNames.put(attnum, rs.getString(2));
                    if (rs.getBoolean(3)) {
                        primaryKey.add(attnum);
                    }
                }
            }
        }
    }

    /** Runs a generated UPDATE/INSERT/DELETE with its positional bindings. */
    static void executeDml(Connection connection, String sql, List<Object> bindings) throws SQLException {
        try (java.sql.PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < bindings.size(); i++) {
                ps.setObject(i + 1, bindings.get(i));
            }
            ps.executeUpdate();
        }
    }

    /**
     * The OID of the single table this result set is drawn from, or empty when the result set has no
     * table-backed column or draws columns from more than one table (and so is not updatable).
     */
    static OptionalInt baseTableOid(RowMetadata metadata) {
        int found = 0;
        for (int i = 1; i <= metadata.columnCount(); i++) {
            int oid = metadata.column(i).tableOid();
            if (oid == 0) {
                continue;
            }
            if (found == 0) {
                found = oid;
            } else if (found != oid) {
                return OptionalInt.empty();
            }
        }
        return found == 0 ? OptionalInt.empty() : OptionalInt.of(found);
    }

    /** Double-quote an identifier, doubling any embedded quote. */
    static String quoteIdentifier(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    /** A schema-qualified, quoted table name; the schema is omitted when blank. */
    static String qualifiedName(String schema, String table) {
        String quotedTable = quoteIdentifier(table);
        return schema == null || schema.isEmpty() ? quotedTable : quoteIdentifier(schema) + "." + quotedTable;
    }

    /** {@code UPDATE <table> SET <c>=? ... WHERE <pk>=? AND ...}; set columns then key columns bind. */
    static String buildUpdate(String qualifiedTable, List<String> setColumns, List<String> keyColumns) {
        StringBuilder sql = new StringBuilder("UPDATE ").append(qualifiedTable).append(" SET ");
        appendAssignments(sql, setColumns, ", ");
        sql.append(" WHERE ");
        appendAssignments(sql, keyColumns, " AND ");
        return sql.toString();
    }

    /** {@code INSERT INTO <table> (<c>, ...) VALUES (?, ...)} in column order. */
    static String buildInsert(String qualifiedTable, List<String> columns) {
        StringBuilder sql =
                new StringBuilder("INSERT INTO ").append(qualifiedTable).append(" (");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(quoteIdentifier(columns.get(i)));
        }
        sql.append(") VALUES (");
        for (int i = 0; i < columns.size(); i++) {
            sql.append(i > 0 ? ", ?" : "?");
        }
        return sql.append(")").toString();
    }

    /** {@code DELETE FROM <table> WHERE <pk>=? AND ...} in key-column order. */
    static String buildDelete(String qualifiedTable, List<String> keyColumns) {
        StringBuilder sql =
                new StringBuilder("DELETE FROM ").append(qualifiedTable).append(" WHERE ");
        appendAssignments(sql, keyColumns, " AND ");
        return sql.toString();
    }

    private static void appendAssignments(StringBuilder sql, List<String> columns, String separator) {
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(separator);
            }
            sql.append(quoteIdentifier(columns.get(i))).append(" = ?");
        }
    }
}
