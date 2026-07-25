package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;

/** Unit tests for the pure {@link UpdatableResultSetSupport} helpers (C23.16). */
class UpdatableResultSetSupportTest {

    @Test
    void baseTableOidIsTheSingleSharedTable() {
        OptionalInt oid =
                UpdatableResultSetSupport.baseTableOid(metadata(new Col(1234, 1), new Col(1234, 2), new Col(0, 0)));
        assertTrue(oid.isPresent());
        assertEquals(1234, oid.getAsInt());
    }

    @Test
    void baseTableOidEmptyWhenNoTableBackedColumn() {
        assertTrue(
                UpdatableResultSetSupport.baseTableOid(metadata(new Col(0, 0))).isEmpty());
    }

    @Test
    void baseTableOidEmptyWhenColumnsSpanTwoTables() {
        assertTrue(UpdatableResultSetSupport.baseTableOid(metadata(new Col(1, 1), new Col(2, 1)))
                .isEmpty());
    }

    @Test
    void quotesIdentifiersAndDoublesEmbeddedQuotes() {
        assertEquals("\"plain\"", UpdatableResultSetSupport.quoteIdentifier("plain"));
        assertEquals("\"we\"\"ird\"", UpdatableResultSetSupport.quoteIdentifier("we\"ird"));
    }

    @Test
    void qualifiedNameOmitsBlankSchema() {
        assertEquals("\"public\".\"t\"", UpdatableResultSetSupport.qualifiedName("public", "t"));
        assertEquals("\"t\"", UpdatableResultSetSupport.qualifiedName("", "t"));
    }

    @Test
    void buildsParameterizedUpdate() {
        String sql = UpdatableResultSetSupport.buildUpdate(
                "\"public\".\"accounts\"", List.of("name", "balance"), List.of("id"));
        assertEquals("UPDATE \"public\".\"accounts\" SET \"name\" = ?, \"balance\" = ? WHERE \"id\" = ?", sql);
    }

    @Test
    void buildsParameterizedInsert() {
        String sql = UpdatableResultSetSupport.buildInsert("\"t\"", List.of("a", "b", "c"));
        assertEquals("INSERT INTO \"t\" (\"a\", \"b\", \"c\") VALUES (?, ?, ?)", sql);
    }

    @Test
    void buildsParameterizedDeleteWithCompositeKey() {
        String sql = UpdatableResultSetSupport.buildDelete("\"t\"", List.of("k1", "k2"));
        assertEquals("DELETE FROM \"t\" WHERE \"k1\" = ? AND \"k2\" = ?", sql);
    }

    private static RowMetadata metadata(Col... cols) {
        List<ColumnMetadata> list = List.of(cols);
        return new RowMetadata() {
            @Override
            public int columnCount() {
                return list.size();
            }

            @Override
            public ColumnMetadata column(int columnIndex) {
                return list.get(columnIndex - 1);
            }

            @Override
            public List<ColumnMetadata> columns() {
                return list;
            }

            @Override
            public int indexOf(String columnName) {
                return -1;
            }
        };
    }

    private record Col(int tableOid, int columnAttributeNumber) implements ColumnMetadata {
        @Override
        public String name() {
            return "c";
        }

        @Override
        public int typeOid() {
            return 23;
        }

        @Override
        public int typeModifier() {
            return -1;
        }
    }
}
