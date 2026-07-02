package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jackdb.pgjava.core.ColumnMetadata;
import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.Row;
import com.jackdb.pgjava.core.RowMetadata;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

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
}
