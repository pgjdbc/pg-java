package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.Row;
import org.postgresql.client.core.RowMetadata;

/**
 * The scrollable (materialized) Row must enforce the same integer range checks as the forward-only
 * SimpleRow, rejecting an out-of-range value rather than silently truncating (analysis-004 Medium/Low
 * cluster: scrollable getInt/getLong lost the forward-only range check).
 */
class MaterializedResultStreamTest {

    private static final RowMetadata ONE_COLUMN = new RowMetadata() {
        @Override
        public int columnCount() {
            return 1;
        }

        @Override
        public ColumnMetadata column(int columnIndex) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ColumnMetadata> columns() {
            return List.of();
        }

        @Override
        public int indexOf(String columnName) {
            return -1;
        }
    };

    private static Row rowOf(Object value) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] {value});
        MaterializedResultStream stream = new MaterializedResultStream(ONE_COLUMN, rows);
        assertTrue(stream.next());
        return stream.currentRow();
    }

    @Test
    void getIntRejectsBigintOutOfRange() {
        // A bigint value beyond int range must throw, not silently truncate (as n.intValue() did).
        Row row = rowOf(3_000_000_000L);
        assertThrows(PgException.class, () -> row.getInt(1));
    }

    @Test
    void getIntReturnsInRangeValue() {
        assertEquals(42, rowOf(42L).getInt(1));
    }

    @Test
    void getLongRejectsNumericBeyondLongRange() {
        Row row = rowOf(new BigDecimal("100000000000000000000"));
        assertThrows(PgException.class, () -> row.getLong(1));
    }

    @Test
    void getLongReturnsInRangeValue() {
        assertEquals(9_000_000_000L, rowOf(9_000_000_000L).getLong(1));
    }

    @Test
    void getBooleanParsesThePostgresTokenSetLikeSimpleRow() {
        // Regression (cleanup-001 J4): this used Boolean.valueOf, so "t" was silently false and
        // garbage was silently false. It must accept the PostgreSQL token set and reject the rest,
        // exactly like the forward-only SimpleRow.
        assertEquals(Boolean.TRUE, rowOf("t").getBoolean(1));
        assertEquals(Boolean.TRUE, rowOf("yes").getBoolean(1));
        assertEquals(Boolean.FALSE, rowOf("f").getBoolean(1));
        assertEquals(Boolean.FALSE, rowOf("off").getBoolean(1));
        assertEquals(Boolean.TRUE, rowOf(Boolean.TRUE).getBoolean(1));
        assertEquals(Boolean.TRUE, rowOf(1).getBoolean(1));
        Row garbage = rowOf("maybe");
        assertThrows(PgException.class, () -> garbage.getBoolean(1));
    }
}
