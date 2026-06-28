package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.RowMetadata;
import java.util.List;
import java.util.OptionalInt;

/**
 * Pure helpers for updatable result sets (C23.16): identifying the single base table a result set
 * is drawn from and generating the parameterized {@code UPDATE}/{@code INSERT}/{@code DELETE} SQL
 * that {@link PgResultSet#updateRow()}, {@code insertRow()}, and {@code deleteRow()} execute.
 *
 * <p>All identifiers are double-quoted (with embedded quotes doubled) so column and table names that
 * collide with keywords or contain unusual characters are handled. No value interpolation happens
 * here; every value is a bind parameter.
 */
final class UpdatableResultSetSupport {

    private UpdatableResultSetSupport() {}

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
