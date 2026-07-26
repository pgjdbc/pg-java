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

    /**
     * The result set JDBC specifies for {@link java.sql.Array#getResultSet()}: one row per element,
     * with the element's 1-based array index in column {@code INDEX} and its value in column
     * {@code VALUE}. The value column carries the element's own type OID, so reads of it convert the
     * way reads of the original column would.
     *
     * @param firstIndex the array index of {@code elements.get(0)}, so a windowed
     *     {@code getResultSet(index, count)} still reports the indexes the caller asked about
     */
    static PgResultSet forArray(List<?> elements, int elementOid, long firstIndex) {
        List<ColumnMetadata> columns = List.of(new Column("INDEX", Oids.INT8, -1), new Column("VALUE", elementOid, -1));
        List<Object[]> rows = new ArrayList<>(elements.size());
        for (int i = 0; i < elements.size(); i++) {
            rows.add(new Object[] {firstIndex + i, elements.get(i)});
        }
        return new PgResultSet(null, new MaterializedResultStream(new Metadata(columns), rows));
    }
}
