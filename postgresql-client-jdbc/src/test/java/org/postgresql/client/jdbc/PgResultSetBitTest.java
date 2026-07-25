package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.protocol.Oids;

/**
 * {@link PgResultSet#getObject} on a bit column follows pgjdbc: a single-bit value (plain {@code bit}
 * / {@code bit(1)}) reads as {@link Boolean}, a wider bit string keeps its 0/1 text form (the compat
 * surface wraps that as PGobject), and the split is decided by value length, not typmod. varbit is
 * untouched: always the text form natively, whatever its width.
 */
class PgResultSetBitTest {

    @Test
    void singleBitReadsAsBoolean() throws SQLException {
        assertEquals(Boolean.FALSE, getObject(Oids.BIT, "0"));
        assertEquals(Boolean.TRUE, getObject(Oids.BIT, "1"));
    }

    @Test
    void widerBitStringKeepsTextForm() throws SQLException {
        assertEquals("0101010100101010101010100101", getObject(Oids.BIT, "0101010100101010101010100101"));
    }

    @Test
    void nullBitReadsAsNull() throws SQLException {
        assertNull(getObject(Oids.BIT, null));
    }

    @Test
    void varbitAlwaysKeepsTextForm() throws SQLException {
        assertEquals("1", getObject(Oids.VARBIT, "1"));
        assertEquals("0101", getObject(Oids.VARBIT, "0101"));
    }

    private static Object getObject(int typeOid, String value) throws SQLException {
        PgResultSet rs = singleColumn(typeOid, value);
        assertTrue(rs.next());
        return rs.getObject(1);
    }

    private static PgResultSet singleColumn(int typeOid, Object value) {
        MaterializedResultStream stream =
                new MaterializedResultStream(singleColumnMetadata(typeOid), List.<Object[]>of(new Object[] {value}));
        return new PgResultSet(null, stream, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    private static RowMetadata singleColumnMetadata(int typeOid) {
        ColumnMetadata column = new ColumnMetadata() {
            @Override
            public String name() {
                return "v";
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
                return "v".equalsIgnoreCase(columnName) ? 1 : -1;
            }
        };
    }
}
