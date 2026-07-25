package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/** {@code Statement.setMaxFieldSize} truncates String and byte[] column values; 0 means no limit (N1.2). */
class PgResultSetMaxFieldSizeTest {

    @Test
    void truncatesStringAndBytesToTheLimit() throws SQLException {
        PgResultSet rs = resultSet();
        rs.setMaxFieldSize(5);
        assertTrue(rs.next());
        assertEquals("abcde", rs.getString(1));
        assertArrayEquals(new byte[] {0, 1, 2, 3, 4}, rs.getBytes(2));
    }

    @Test
    void zeroMeansNoTruncation() throws SQLException {
        PgResultSet rs = resultSet();
        rs.setMaxFieldSize(0);
        assertTrue(rs.next());
        assertEquals("abcdefghij", rs.getString(1));
        assertEquals(10, rs.getBytes(2).length);
    }

    private static PgResultSet resultSet() {
        return new PgResultSet(null, new OneRow(), ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    /** A single-row stream whose row returns a 10-char String and a 10-byte array from every column. */
    private static final class OneRow implements PgResultStream {
        private boolean done;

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
            return ROW;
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

    private static final Row ROW = new Row() {
        @Override
        public int columnCount() {
            return 2;
        }

        @Override
        public int indexOf(String columnName) {
            return -1;
        }

        @Override
        public boolean isNull(int columnIndex) {
            return false;
        }

        @Override
        public String getString(int columnIndex) {
            return "abcdefghij";
        }

        @Override
        public String getString(String columnName) {
            return "abcdefghij";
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
            byte[] bytes = new byte[10];
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = (byte) i;
            }
            return bytes;
        }

        @Override
        public Object getObject(int columnIndex) {
            return null;
        }

        @Override
        public <T> T get(int columnIndex, Class<T> type) {
            return null;
        }
    };

    // Column 1 is text (exercised via getString); column 2 is bytea (exercised via getBytes, which
    // is bytea-only). Both truncate to maxFieldSize.
    private static final ColumnMetadata TEXT_COLUMN = column(Oids.TEXT);
    private static final ColumnMetadata BYTEA_COLUMN = column(Oids.BYTEA);

    private static ColumnMetadata column(int typeOid) {
        return new ColumnMetadata() {
            @Override
            public String name() {
                return "c";
            }

            @Override
            public int typeOid() {
                return typeOid;
            }

            @Override
            public int typeModifier() {
                return -1;
            }

            @Override
            public int tableOid() {
                return 0;
            }

            @Override
            public int columnAttributeNumber() {
                return 0;
            }
        };
    }

    private static final RowMetadata META = new RowMetadata() {
        @Override
        public int columnCount() {
            return 2;
        }

        @Override
        public ColumnMetadata column(int columnIndex) {
            return columnIndex == 2 ? BYTEA_COLUMN : TEXT_COLUMN;
        }

        @Override
        public List<ColumnMetadata> columns() {
            return List.of(TEXT_COLUMN, BYTEA_COLUMN);
        }

        @Override
        public int indexOf(String columnName) {
            return -1;
        }
    };
}
