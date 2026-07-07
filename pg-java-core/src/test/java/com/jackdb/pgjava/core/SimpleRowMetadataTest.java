package com.jackdb.pgjava.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.jackdb.pgjava.protocol.ProtocolConstants;
import com.jackdb.pgjava.protocol.message.FieldDescription;
import com.jackdb.pgjava.protocol.message.RowDescription;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests that {@link SimpleRowMetadata} threads the source table OID, attnum, and wire format. */
class SimpleRowMetadataTest {

    @Test
    void carriesPerColumnFormatFromRowDescription() {
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("a", 0, 0, 23, 4, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("b", 0, 0, 20, 8, -1, ProtocolConstants.FORMAT_BINARY)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        assertEquals(ProtocolConstants.FORMAT_TEXT, metadata.column(1).format());
        assertEquals(ProtocolConstants.FORMAT_BINARY, metadata.column(2).format());
    }

    @Test
    void carriesTableOidAndAttributeNumberFromRowDescription() {
        // A direct table column reference and an expression column (no table backing).
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("id", 1234, 2, 23, 4, -1, 0),
                new FieldDescription("computed", 0, 0, 23, 4, -1, 0)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        ColumnMetadata id = metadata.column(1);
        assertEquals(1234, id.tableOid());
        assertEquals(2, id.columnAttributeNumber());

        ColumnMetadata computed = metadata.column(2);
        assertEquals(0, computed.tableOid());
        assertEquals(0, computed.columnAttributeNumber());
    }

    @Test
    void indexOfResolvesLabelsCaseInsensitivelyFirstMatchWins() {
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("id", 0, 0, 23, 4, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("Name", 0, 0, 25, -1, -1, ProtocolConstants.FORMAT_TEXT),
                // Duplicate label "id" at a higher index must not win.
                new FieldDescription("id", 0, 0, 23, 4, -1, ProtocolConstants.FORMAT_TEXT)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        // Exact and case-insensitive resolution to the correct 1-based column.
        assertEquals(1, metadata.indexOf("id"));
        assertEquals(1, metadata.indexOf("ID"));
        assertEquals(2, metadata.indexOf("name"));
        assertEquals(2, metadata.indexOf("NAME"));
        // First match wins for a duplicate label, and repeats stay stable after the lazy map builds.
        assertEquals(1, metadata.indexOf("id"));
        assertEquals(2, metadata.indexOf("Name"));
        // Unknown label reports -1 (callers translate to their own not-found error).
        assertEquals(-1, metadata.indexOf("missing"));
    }

    @Test
    void indexOfPrefersAnExactCaseMatchOverTheCaseInsensitiveFallback() { // analysis-005 F6
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("ID", 0, 0, 23, 4, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("id", 0, 0, 23, 4, -1, ProtocolConstants.FORMAT_TEXT)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        // With labels differing only by case, an exact match beats the case-insensitive
        // first-match rule (pgjdbc precedence)...
        assertEquals(1, metadata.indexOf("ID"));
        assertEquals(2, metadata.indexOf("id"));
        // ...and a label matching neither exactly still falls back case-insensitively.
        assertEquals(1, metadata.indexOf("Id"));
    }

    @Test
    void indexOfOnEmptyMetadataReportsNotFound() {
        assertEquals(-1, SimpleRowMetadata.EMPTY.indexOf("anything"));
    }

    @Test
    void columnsPreserveOrderAndStayImmutable() {
        // Task 12: of() now fills an exact-sized array and wraps it once; the wrapped list must keep
        // the RowDescription order and stay unmodifiable, exactly as the prior List.copyOf did.
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("a", 0, 0, 23, 4, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("b", 0, 0, 25, -1, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("c", 0, 0, 20, 8, -1, ProtocolConstants.FORMAT_BINARY)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        List<ColumnMetadata> columns = metadata.columns();
        assertEquals(3, metadata.columnCount());
        assertEquals(3, columns.size());
        assertEquals("a", columns.get(0).name());
        assertEquals("b", columns.get(1).name());
        assertEquals("c", columns.get(2).name());
        assertThrows(UnsupportedOperationException.class, () -> columns.set(0, columns.get(1)));
    }

    @Test
    void columnMetadataDefaultsToNoTable() {
        // The default methods on the interface report "no table" for synthetic implementations.
        ColumnMetadata synthetic = new ColumnMetadata() {
            @Override
            public String name() {
                return "x";
            }

            @Override
            public int typeOid() {
                return 23;
            }

            @Override
            public int typeModifier() {
                return -1;
            }
        };

        assertEquals(0, synthetic.tableOid());
        assertEquals(0, synthetic.columnAttributeNumber());
        assertEquals(ProtocolConstants.FORMAT_TEXT, synthetic.format());
    }
}
