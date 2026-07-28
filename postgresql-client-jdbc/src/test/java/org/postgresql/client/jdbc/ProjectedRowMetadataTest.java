package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;

/** The column projection behind generated-keys-by-index (N3.10). */
class ProjectedRowMetadataTest {

    /** A column carrying just the two facts these tests read back. */
    private record Column(String name, int typeOid) implements ColumnMetadata {
        @Override
        public int typeModifier() {
            return -1;
        }
    }

    /** A minimal RowMetadata over column names, with the OID standing in for identity. */
    private static RowMetadata metadata(String... names) {
        List<ColumnMetadata> columns = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            columns.add(new Column(names[i], 20 + i));
        }
        return new RowMetadata() {
            @Override
            public int columnCount() {
                return columns.size();
            }

            @Override
            public ColumnMetadata column(int columnIndex) {
                return columns.get(columnIndex - 1);
            }

            @Override
            public List<ColumnMetadata> columns() {
                return columns;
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
        };
    }

    @Test
    void keepsOnlyTheSelectedColumns() {
        ProjectedRowMetadata projected = new ProjectedRowMetadata(metadata("id", "name", "created"), new int[] {0, 2});
        assertEquals(2, projected.columnCount());
        assertEquals("id", projected.column(1).name());
        assertEquals("created", projected.column(2).name());
        assertEquals(
                List.of("id", "created"),
                projected.columns().stream().map(ColumnMetadata::name).toList());
    }

    /** The projection is an ordered selection, so the caller's order is the output order. */
    @Test
    void honorsTheRequestedOrder() {
        ProjectedRowMetadata projected = new ProjectedRowMetadata(metadata("a", "b", "c"), new int[] {2, 0});
        assertEquals("c", projected.column(1).name());
        assertEquals("a", projected.column(2).name());
        assertEquals(22, projected.columnTypeOid(1), "type OIDs follow the same mapping as the names");
        assertEquals(20, projected.columnTypeOid(2));
    }

    @Test
    void indexOfSearchesTheProjectedColumnsOnly() {
        ProjectedRowMetadata projected = new ProjectedRowMetadata(metadata("a", "b", "c"), new int[] {0, 2});
        assertEquals(1, projected.indexOf("a"));
        assertEquals(2, projected.indexOf("c"));
        assertEquals(-1, projected.indexOf("b"), "a column that was projected away is not findable");
    }

    @Test
    void rejectsAnIndexOutsideTheProjection() {
        ProjectedRowMetadata projected = new ProjectedRowMetadata(metadata("a", "b", "c"), new int[] {1});
        assertThrows(IndexOutOfBoundsException.class, () -> projected.column(2));
        assertThrows(IndexOutOfBoundsException.class, () -> projected.column(0));
    }

    @Test
    void rowsAreNarrowedTheSameWay() {
        List<Object[]> rows = List.of(new Object[] {1, "a", 10}, new Object[] {2, "b", 20});
        List<Object[]> projected = ProjectedRowMetadata.project(rows, new int[] {2, 0});
        assertEquals(2, projected.size());
        assertArrayEquals(new Object[] {10, 1}, projected.get(0));
        assertArrayEquals(new Object[] {20, 2}, projected.get(1));
    }

    /** Selecting the same column twice is legal: the caller asked for it twice. */
    @Test
    void aRepeatedIndexIsProjectedTwice() {
        ProjectedRowMetadata projected = new ProjectedRowMetadata(metadata("a", "b"), new int[] {0, 0});
        assertEquals(2, projected.columnCount());
        assertEquals("a", projected.column(1).name());
        assertEquals("a", projected.column(2).name());
        assertArrayEquals(
                new Object[] {1, 1},
                ProjectedRowMetadata.project(List.<Object[]>of(new Object[] {1, 2}), new int[] {0, 0})
                        .get(0));
    }
}
