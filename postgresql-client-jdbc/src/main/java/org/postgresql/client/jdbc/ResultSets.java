package org.postgresql.client.jdbc;

import java.util.ArrayList;
import java.util.List;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.Oids;
import org.postgresql.client.core.RowMetadata;

/**
 * Small factories for in-memory JDBC result sets (C23.12), used by {@link PgDatabaseMetaData} to
 * return catalog result sets with the JDBC-specified column shape. The first cut returns these
 * empty; populating them from catalog queries is deferred (C23.16).
 */
final class ResultSets {

    private ResultSets() {}

    /** A {@link ColumnMetadata} for a synthetic text column. */
    private record Column(String name, int typeOid, int typeModifier) implements ColumnMetadata {}

    /** A {@link RowMetadata} over a fixed list of columns, with case-insensitive name lookup. */
    private record Metadata(List<ColumnMetadata> columns) implements RowMetadata {
        @Override
        public int columnCount() {
            return columns.size();
        }

        @Override
        public ColumnMetadata column(int columnIndex) {
            return columns.get(columnIndex - 1);
        }

        @Override
        public int indexOf(String columnName) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).name().equalsIgnoreCase(columnName)) {
                    return i + 1;
                }
            }
            return -1;
        }
    }

    static RowMetadata metadata(String... columnNames) {
        List<ColumnMetadata> columns = new ArrayList<>(columnNames.length);
        for (String name : columnNames) {
            columns.add(new Column(name, Oids.TEXT, -1));
        }
        return new Metadata(List.copyOf(columns));
    }

    /** An empty result set with the given column names (all reported as text). */
    static PgResultSet empty(String... columnNames) {
        return new PgResultSet(null, new MaterializedResultStream(metadata(columnNames), List.of()));
    }

    /** A result set with the given column names and pre-decoded rows. */
    static PgResultSet of(List<Object[]> rows, String... columnNames) {
        return new PgResultSet(null, new MaterializedResultStream(metadata(columnNames), rows));
    }
}
