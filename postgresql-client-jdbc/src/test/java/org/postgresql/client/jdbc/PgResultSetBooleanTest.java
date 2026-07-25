package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.Row;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.protocol.Oids;

/**
 * getBoolean over a numeric/float column. JDBC permits the conversion (spec Appendix B, Table B-6)
 * even though the canonical parse only accepts t/f/1/0/yes/no/on/off, so a value the core parse
 * rejects (for example the float text "1.0") must fall back to the numeric convention -- 0 => false,
 * any non-zero => true, matching pgjdbc (pgjdbc compat suite: PreparedStatementTest.testSetFloatString).
 */
class PgResultSetBooleanTest {

    @Test
    void nonZeroFloatTextReadsAsTrue() throws SQLException {
        PgResultSet rs = resultSet("1.0");
        assertTrue(rs.next());
        assertTrue(rs.getBoolean(1));
        assertFalse(rs.wasNull());
    }

    @Test
    void zeroFloatTextReadsAsFalse() throws SQLException {
        PgResultSet rs = resultSet("0.0");
        assertTrue(rs.next());
        assertFalse(rs.getBoolean(1));
        assertFalse(rs.wasNull());
    }

    @Test
    void numbersOtherThanOneAndZeroAreACoercionError() throws SQLException {
        // JDBC (and pgjdbc): only 1 and 0 convert; 2/5/-1 are errors with SQLSTATE 42846 and
        // pgjdbc's exact message (its suite asserts it verbatim).
        for (String value : new String[] {"2", "5", "-1", "2.0"}) {
            PgResultSet rs = resultSet(value);
            assertTrue(rs.next());
            SQLException e = assertThrows(SQLException.class, () -> rs.getBoolean(1));
            org.junit.jupiter.api.Assertions.assertEquals("42846", e.getSQLState(), value);
            org.junit.jupiter.api.Assertions.assertEquals("Cannot cast to boolean: \"" + value + "\"", e.getMessage());
        }
    }

    @Test
    void nonNumericTextStillFailsLoudly() throws SQLException {
        PgResultSet rs = resultSet("banana");
        assertTrue(rs.next());
        SQLException e = assertThrows(SQLException.class, () -> rs.getBoolean(1));
        org.junit.jupiter.api.Assertions.assertEquals("42846", e.getSQLState());
    }

    /**
     * A result set of one column holding {@code value}, where the row rejects the non-canonical
     * value from the boolean parse exactly as the live {@code SimpleRow} does, so the JDBC-layer
     * numeric fallback is what is under test.
     */
    private static PgResultSet resultSet(String value) {
        RowMetadata metadata = singleFloatColumn();
        PgResultStream stream = new PgResultStream() {
            private boolean consumed;

            @Override
            public boolean next() {
                if (consumed) {
                    return false;
                }
                consumed = true;
                return true;
            }

            @Override
            public Row currentRow() {
                return row(value);
            }

            @Override
            public RowMetadata metadata() {
                return metadata;
            }

            @Override
            public org.postgresql.client.core.ResultSummary summary() {
                throw new UnsupportedOperationException();
            }

            @Override
            public void close() {}
        };
        return new PgResultSet(null, stream, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    /** A single-column row whose boolean getters reject the value the way the strict core parse does. */
    private static Row row(String value) {
        return new Row() {
            @Override
            public int columnCount() {
                return 1;
            }

            @Override
            public int indexOf(String columnName) {
                return "n".equalsIgnoreCase(columnName) ? 1 : -1;
            }

            @Override
            public boolean isNull(int columnIndex) {
                return value == null;
            }

            @Override
            public String getString(int columnIndex) {
                return value;
            }

            @Override
            public String getString(String columnName) {
                return value;
            }

            @Override
            public Boolean getBoolean(int columnIndex) {
                throw new PgException("cannot convert column " + columnIndex + " to boolean: " + value);
            }

            @Override
            public boolean getBooleanPrimitive(int columnIndex) {
                throw new PgException("cannot convert column " + columnIndex + " to boolean: " + value);
            }

            @Override
            public Integer getInt(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Long getLong(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Double getDouble(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int getIntPrimitive(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public long getLongPrimitive(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public double getDoublePrimitive(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public byte[] getBytes(int columnIndex) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Object getObject(int columnIndex) {
                return value;
            }

            @Override
            public <T> T get(int columnIndex, Class<T> type) {
                return type.cast(value);
            }
        };
    }

    private static RowMetadata singleFloatColumn() {
        ColumnMetadata column = new ColumnMetadata() {
            @Override
            public String name() {
                return "n";
            }

            @Override
            public int typeOid() {
                return Oids.FLOAT8;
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
        return new RowMetadata() {
            @Override
            public int columnCount() {
                return 1;
            }

            @Override
            public ColumnMetadata column(int columnIndex) {
                return column;
            }

            @Override
            public List<ColumnMetadata> columns() {
                return List.of(column);
            }

            @Override
            public int indexOf(String columnName) {
                return "n".equalsIgnoreCase(columnName) ? 1 : -1;
            }
        };
    }
}
