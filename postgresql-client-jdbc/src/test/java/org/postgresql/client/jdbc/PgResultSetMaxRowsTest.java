package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

/**
 * When a forward-only result set reaches {@code Statement.setMaxRows}, it must close the underlying
 * stream so the connection is freed without waiting for an explicit {@code close()} (N3.7).
 */
class PgResultSetMaxRowsTest {

    @Test
    void reachingMaxRowsClosesTheStreamOnce() throws SQLException {
        CountingStream stream = new CountingStream(5);
        PgResultSet rs = new PgResultSet(null, stream, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        rs.setMaxRows(2);

        assertTrue(rs.next());
        assertTrue(rs.next());
        assertEquals(0, stream.closeCount, "stream stays open while rows are still being surfaced");

        assertFalse(rs.next(), "the third next() is capped by maxRows");
        assertEquals(1, stream.closeCount, "hitting maxRows drains the stream to free the connection");

        rs.close();
        assertEquals(1, stream.closeCount, "close() does not double-close an already-drained stream");
    }

    @Test
    void naturalEndDoesNotDependOnMaxRowsDrain() throws SQLException {
        CountingStream stream = new CountingStream(1);
        PgResultSet rs = new PgResultSet(null, stream, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);

        assertTrue(rs.next());
        assertFalse(rs.next());
        rs.close();
        assertEquals(1, stream.closeCount);
    }

    /** A minimal forward-only stream over {@code rows} single-column rows that counts close() calls. */
    private static final class CountingStream implements PgResultStream {
        private final int rows;
        private int position;
        int closeCount;

        CountingStream(int rows) {
            this.rows = rows;
        }

        @Override
        public boolean next() {
            if (position >= rows) {
                return false;
            }
            position++;
            return true;
        }

        @Override
        public Row currentRow() {
            return null; // values are not read in this test
        }

        @Override
        public RowMetadata metadata() {
            return SINGLE_INT_COLUMN;
        }

        @Override
        public ResultSummary summary() {
            return null;
        }

        @Override
        public void close() {
            closeCount++;
        }
    }

    private static final ColumnMetadata INT_COLUMN = new ColumnMetadata() {
        @Override
        public String name() {
            return "n";
        }

        @Override
        public int typeOid() {
            return Oids.INT4;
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

    private static final RowMetadata SINGLE_INT_COLUMN = new RowMetadata() {
        @Override
        public int columnCount() {
            return 1;
        }

        @Override
        public ColumnMetadata column(int columnIndex) {
            return INT_COLUMN;
        }

        @Override
        public List<ColumnMetadata> columns() {
            return List.of(INT_COLUMN);
        }

        @Override
        public int indexOf(String columnName) {
            return "n".equalsIgnoreCase(columnName) ? 1 : -1;
        }
    };
}
