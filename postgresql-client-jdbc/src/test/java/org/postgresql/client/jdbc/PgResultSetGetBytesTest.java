package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;
import org.postgresql.client.protocol.Oids;

/**
 * {@link PgResultSet#getBytes} splits by type: bytea decodes through the row/codec, while every other
 * type (which core rejects as out-of-spec) falls back to the value's text representation as bytes, for
 * pgjdbc compatibility.
 */
class PgResultSetGetBytesTest {

    @Test
    void getBytesReturnsDecodedBytesForBytea() throws SQLException {
        PgResultSet rs = singleColumn(Oids.BYTEA, new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF});
        assertTrue(rs.next());
        assertArrayEquals(new byte[] {(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}, rs.getBytes(1));
    }

    @Test
    void getBytesFallsBackToTextBytesForNonBytea() throws SQLException {
        // Core would reject getBytes on int4; the JDBC layer hands back the text form's bytes instead.
        PgResultSet rs = singleColumn(Oids.INT4, 1234);
        assertTrue(rs.next());
        assertArrayEquals("1234".getBytes(StandardCharsets.UTF_8), rs.getBytes(1));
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
