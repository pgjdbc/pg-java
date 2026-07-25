package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.ResultSummary;
import org.postgresql.client.core.Row;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.protocol.Oids;

/**
 * Task 14: getBigDecimal returns a numeric column's already-decoded BigDecimal directly (and converts
 * exact integers without a String), rather than forcing the {@code new BigDecimal(getString().trim())}
 * text round-trip; only float/text values still take the text path.
 */
class PgResultSetBigDecimalTest {

    @Test
    void numericColumnReturnsItsBigDecimalWithoutAStringRoundTrip() throws SQLException {
        BigDecimal value = new BigDecimal("12.340");
        // getString throws in this row, so a passing assertion proves getBigDecimal never took the text path.
        PgResultSet rs = directResultSet(value);
        rs.next();
        assertEquals(value, rs.getBigDecimal(1));
    }

    @Test
    void integerNaturalTypeConvertsWithoutAStringRoundTrip() throws SQLException {
        PgResultSet rs = directResultSet(5_000_000_000L);
        rs.next();
        assertEquals(new BigDecimal("5000000000"), rs.getBigDecimal(1));
    }

    @Test
    void doubleFallsBackToTheTextPath() throws SQLException {
        PgResultSet rs = textResultSet(3.5d, "3.50");
        rs.next();
        // The text form (not BigDecimal.valueOf(3.5)) drives the result, preserving decimal-string scale.
        assertEquals(new BigDecimal("3.50"), rs.getBigDecimal(1));
    }

    @Test
    void nullReturnsNull() throws SQLException {
        PgResultSet rs = textResultSet(null, null);
        rs.next();
        assertNull(rs.getBigDecimal(1));
    }

    /** A result set whose row throws if getString is called, catching an unwanted text round-trip. */
    private static PgResultSet directResultSet(Object naturalValue) {
        return resultSet(new ValueRow(naturalValue, null, true));
    }

    /** A result set whose row returns {@code text} from getString for the fallback path. */
    private static PgResultSet textResultSet(Object naturalValue, String text) {
        return resultSet(new ValueRow(naturalValue, text, false));
    }

    private static PgResultSet resultSet(Row row) {
        return new PgResultSet(null, new OneValueStream(row), ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    private static final class OneValueStream implements PgResultStream {
        private final Row row;
        private boolean done;

        OneValueStream(Row row) {
            this.row = row;
        }

        @Override
        public boolean next() {
            if (done) {
                return false;
            }
            done = true;
            return true;
        }

        @Override
        public Row currentRow() {
            return row;
        }

        @Override
        public RowMetadata metadata() {
            return META;
        }

        @Override
        public ResultSummary summary() {
            return null;
        }

        @Override
        public void close() {}
    }

    /** A one-column row exposing a fixed natural value via getObject and a text form via getString. */
    private record ValueRow(Object value, String text, boolean failOnGetString) implements Row {
        @Override
        public int columnCount() {
            return 1;
        }

        @Override
        public int indexOf(String columnName) {
            return -1;
        }

        @Override
        public boolean isNull(int columnIndex) {
            return value == null;
        }

        @Override
        public Object getObject(int columnIndex) {
            return value;
        }

        @Override
        public String getString(int columnIndex) {
            if (failOnGetString) {
                throw new IllegalStateException("getString must not be called on the direct BigDecimal path");
            }
            return text;
        }

        @Override
        public String getString(String columnName) {
            return getString(1);
        }

        @Override
        public Boolean getBoolean(int columnIndex) {
            return null;
        }

        @Override
        public Integer getInt(int columnIndex) {
            return null;
        }

        @Override
        public Long getLong(int columnIndex) {
            return null;
        }

        @Override
        public Double getDouble(int columnIndex) {
            return null;
        }

        @Override
        public int getIntPrimitive(int columnIndex) {
            return 0;
        }

        @Override
        public long getLongPrimitive(int columnIndex) {
            return 0L;
        }

        @Override
        public double getDoublePrimitive(int columnIndex) {
            return 0d;
        }

        @Override
        public boolean getBooleanPrimitive(int columnIndex) {
            return false;
        }

        @Override
        public byte[] getBytes(int columnIndex) {
            return null;
        }

        @Override
        public <T> T get(int columnIndex, Class<T> type) {
            return null;
        }
    }

    private static final RowMetadata META = new RowMetadata() {
        @Override
        public int columnCount() {
            return 1;
        }

        @Override
        public ColumnMetadata column(int columnIndex) {
            return new ColumnMetadata() {
                @Override
                public String name() {
                    return "n";
                }

                @Override
                public int typeOid() {
                    return Oids.NUMERIC;
                }

                @Override
                public int typeModifier() {
                    return -1;
                }
            };
        }

        @Override
        public List<ColumnMetadata> columns() {
            return List.of(column(1));
        }

        @Override
        public int indexOf(String columnName) {
            return "n".equals(columnName) ? 1 : -1;
        }
    };
}
