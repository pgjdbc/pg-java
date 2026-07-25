package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.client.protocol.Oids;
import org.postgresql.client.protocol.ProtocolConstants;
import org.postgresql.client.protocol.message.FieldDescription;
import org.postgresql.client.protocol.message.RowDescription;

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
    void directAccessorsReadFormatAndTypeOidFromTheArrays() {
        // Task 15: the hot row path reads format/type OID without materializing a ColumnMetadata.
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("id", 0, 0, Oids.INT4, 4, -1, ProtocolConstants.FORMAT_BINARY),
                new FieldDescription("label", 0, 0, Oids.TEXT, -1, -1, ProtocolConstants.FORMAT_TEXT)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        assertEquals(ProtocolConstants.FORMAT_BINARY, metadata.columnFormat(1));
        assertEquals(Oids.INT4, metadata.columnTypeOid(1));
        assertEquals(ProtocolConstants.FORMAT_TEXT, metadata.columnFormat(2));
        assertEquals(Oids.TEXT, metadata.columnTypeOid(2));
    }

    @Test
    void columnsAreMaterializedLazilyAndCached() {
        // Task 15: the ColumnMetadata list is built only when columns() is asked for, then reused.
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("a", 0, 0, Oids.INT4, 4, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("b", 0, 0, Oids.TEXT, -1, -1, ProtocolConstants.FORMAT_TEXT)));

        SimpleRowMetadata metadata = SimpleRowMetadata.of(description);

        List<ColumnMetadata> first = metadata.columns();
        assertSame(first, metadata.columns(), "columns() is cached after first materialization");
        assertSame(first.get(0), metadata.column(1), "column() reads the same cached objects");
        assertEquals(Oids.INT4, metadata.column(1).typeOid());
    }

    @Test
    void withResultFormatsOverridesPerColumnFormatKeepingEverythingElse() {
        // Task 1: the named execute skips the portal Describe, so it seeds metadata from the
        // (all-text) statement Describe adjusted to the Bind's per-column result formats.
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("id", 1234, 2, Oids.INT4, 4, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("label", 0, 0, Oids.TEXT, -1, -1, ProtocolConstants.FORMAT_TEXT)));
        RowMetadata base = SimpleRowMetadata.of(description);

        RowMetadata adjusted = SimpleRowMetadata.withResultFormats(
                base, new int[] {ProtocolConstants.FORMAT_BINARY, ProtocolConstants.FORMAT_TEXT});

        assertEquals(ProtocolConstants.FORMAT_BINARY, adjusted.column(1).format());
        assertEquals(ProtocolConstants.FORMAT_TEXT, adjusted.column(2).format());
        // Everything other than the format is carried through unchanged.
        assertEquals("id", adjusted.column(1).name());
        assertEquals(Oids.INT4, adjusted.column(1).typeOid());
        assertEquals(1234, adjusted.column(1).tableOid());
        assertEquals(2, adjusted.column(1).columnAttributeNumber());
    }

    @Test
    void withResultFormatsLeavesEveryColumnTextForTheCompactAllTextVector() {
        RowDescription description = new RowDescription(List.of(
                new FieldDescription("a", 0, 0, Oids.TEXT, -1, -1, ProtocolConstants.FORMAT_TEXT),
                new FieldDescription("b", 0, 0, Oids.TEXT, -1, -1, ProtocolConstants.FORMAT_TEXT)));
        RowMetadata base = SimpleRowMetadata.of(description);

        // An empty result-format vector is the "all text" wire form.
        RowMetadata adjusted = SimpleRowMetadata.withResultFormats(base, new int[0]);

        assertEquals(ProtocolConstants.FORMAT_TEXT, adjusted.column(1).format());
        assertEquals(ProtocolConstants.FORMAT_TEXT, adjusted.column(2).format());
    }

    @Test
    void withResultFormatsOnZeroColumnsIsEmpty() {
        assertEquals(
                0,
                SimpleRowMetadata.withResultFormats(SimpleRowMetadata.EMPTY, new int[0])
                        .columnCount());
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
