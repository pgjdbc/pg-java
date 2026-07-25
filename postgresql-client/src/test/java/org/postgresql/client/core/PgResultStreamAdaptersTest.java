package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Exercises the default cursor adapters on {@link PgResultStream} with an in-memory stream. */
class PgResultStreamAdaptersTest {

    @Test
    void forEachVisitsEveryRowAndCloses() {
        FakeResultStream stream = new FakeResultStream(List.of("a", "b", "c"));
        List<String> seen = new ArrayList<>();
        stream.forEach(row -> seen.add(row.getString(1)));
        assertEquals(List.of("a", "b", "c"), seen);
        assertTrue(stream.closed);
    }

    @Test
    void mapCollectsMappedValues() {
        List<String> values = new FakeResultStream(List.of("x", "y"))
                .map(row -> row.getString(1).toUpperCase());
        assertEquals(List.of("X", "Y"), values);
    }

    @Test
    void countCountsRows() {
        assertEquals(3, new FakeResultStream(List.of("a", "b", "c")).count());
        assertEquals(0, new FakeResultStream(List.of()).count());
    }

    @Test
    void oneRequiresExactlyOneRow() {
        assertEquals("only", new FakeResultStream(List.of("only")).one(row -> row.getString(1)));
        assertThrows(PgException.class, () -> new FakeResultStream(List.of()).one(row -> row.getString(1)));
        assertThrows(PgException.class, () -> new FakeResultStream(List.of("a", "b")).one(row -> row.getString(1)));
    }

    @Test
    void atMostOneAllowsZeroOrOne() {
        assertEquals(Optional.empty(), new FakeResultStream(List.of()).atMostOne(row -> row.getString(1)));
        assertEquals(Optional.of("solo"), new FakeResultStream(List.of("solo")).atMostOne(row -> row.getString(1)));
        assertThrows(
                PgException.class, () -> new FakeResultStream(List.of("a", "b")).atMostOne(row -> row.getString(1)));
    }

    /** A minimal {@link PgResultStream} over a list of single-column string rows. */
    private static final class FakeResultStream implements PgResultStream {

        private final List<String> rows;
        private int index = -1;
        boolean closed;

        FakeResultStream(List<String> rows) {
            this.rows = rows;
        }

        @Override
        public boolean next() {
            if (index + 1 >= rows.size()) {
                return false;
            }
            index++;
            return true;
        }

        @Override
        public Row currentRow() {
            String value = rows.get(index);
            return new StubRow(value);
        }

        @Override
        public RowMetadata metadata() {
            return SimpleRowMetadata.EMPTY;
        }

        @Override
        public ResultSummary summary() {
            return null;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** A one-column row that returns a fixed string for column 1. */
    private record StubRow(String value) implements Row {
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
        public String getString(int columnIndex) {
            return value;
        }

        @Override
        public String getString(String columnName) {
            return value;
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
        public Object getObject(int columnIndex) {
            return value;
        }

        @Override
        public <T> T get(int columnIndex, Class<T> type) {
            return type.cast(value);
        }
    }
}
