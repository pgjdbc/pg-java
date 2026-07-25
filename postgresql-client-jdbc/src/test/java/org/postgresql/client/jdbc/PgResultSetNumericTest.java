package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.protocol.Oids;

/**
 * The integer getters must reject values that fall outside the target Java type's range rather
 * than silently narrowing them (N3.7).
 */
class PgResultSetNumericTest {

    private static PgResultSet resultSet(Object value) {
        RowMetadata metadata = singleIntColumn();
        MaterializedResultStream stream =
                new MaterializedResultStream(metadata, List.<Object[]>of(new Object[] {value}));
        return new PgResultSet(null, stream, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    @Test
    void getByteRejectsOutOfRangeValue() throws SQLException {
        PgResultSet rs = resultSet(300);
        assertTrue(rs.next());
        assertThrows(SQLException.class, () -> rs.getByte(1));
    }

    @Test
    void getByteAcceptsInRangeValue() throws SQLException {
        PgResultSet rs = resultSet(100);
        assertTrue(rs.next());
        assertEquals((byte) 100, rs.getByte(1));
    }

    @Test
    void getShortRejectsOutOfRangeValue() throws SQLException {
        PgResultSet rs = resultSet(40_000);
        assertTrue(rs.next());
        assertThrows(SQLException.class, () -> rs.getShort(1));
    }

    @Test
    void getShortAcceptsInRangeValue() throws SQLException {
        PgResultSet rs = resultSet(300);
        assertTrue(rs.next());
        assertEquals((short) 300, rs.getShort(1));
    }

    @Test
    void nullReadsAsZero() throws SQLException {
        PgResultSet rs = resultSet(null);
        assertTrue(rs.next());
        assertEquals((byte) 0, rs.getByte(1));
        assertEquals((short) 0, rs.getShort(1));
    }

    private static RowMetadata singleIntColumn() {
        ColumnMetadata column = new ColumnMetadata() {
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
