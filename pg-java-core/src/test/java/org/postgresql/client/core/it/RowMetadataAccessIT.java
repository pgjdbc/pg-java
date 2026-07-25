package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.RowMetadata;

/**
 * Exercises the result-access contract where {@link RowMetadata} and {@link org.postgresql.client.core.Row}
 * must agree: 1-based column indexing, case-insensitive name lookup, column-count parity between the
 * metadata descriptor and each row, metadata that is captured at prime and stays stable across (and
 * after) iteration, and metadata that is present even for a zero-row result. The skeleton interfaces
 * under test are defined by ADR-0006 and these run against a real PostgreSQL per ADR-0003.
 */
@Timeout(60)
class RowMetadataAccessIT extends AbstractPostgresIT {

    private static CoreConnection connection;

    @BeforeAll
    static void open() {
        connection = PgConnections.connect(connectionConfig().build());
    }

    @AfterAll
    static void close() {
        if (connection != null) {
            connection.close();
        }
    }

    @Test
    void columnCountMatchesColumnsList() {
        try (PgResultStream rs = connection.execute("SELECT 1,2,3")) {
            RowMetadata metadata = rs.metadata();
            assertEquals(3, metadata.columnCount());
            assertEquals(3, metadata.columns().size());
        }
    }

    @Test
    void columnIsOneBased() {
        try (PgResultStream rs = connection.execute("SELECT 10 AS a, 20 AS b")) {
            RowMetadata metadata = rs.metadata();
            assertEquals("a", metadata.column(1).name());
            assertEquals("b", metadata.column(2).name());

            ColumnMetadata first = metadata.column(1);
            ColumnMetadata fromList = metadata.columns().get(0);
            assertEquals(first.name(), fromList.name());
            assertEquals(first.typeOid(), fromList.typeOid());
        }
    }

    @Test
    void indexOfRoundTrip() {
        try (PgResultStream rs = connection.execute("SELECT 1 AS a, 2 AS b, 3 AS c")) {
            RowMetadata metadata = rs.metadata();
            assertEquals(1, metadata.indexOf("a"));
            assertEquals(2, metadata.indexOf("B"));
            assertEquals(3, metadata.indexOf("c"));
            assertEquals(-1, metadata.indexOf("nope"));
        }
    }

    @Test
    void rowColumnCountMatchesMetadata() {
        try (PgResultStream rs = connection.execute("SELECT 1,2")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(2, rs.currentRow().columnCount());
            assertEquals(rs.metadata().columnCount(), rs.currentRow().columnCount());
        }
    }

    @Test
    void getByColumnName() {
        try (PgResultStream rs = connection.execute("SELECT 7 AS seven, 'hi' AS greeting")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals("hi", rs.currentRow().getString("greeting"));
            assertEquals("hi", rs.currentRow().getString("GREETING"));
        }
    }

    @Test
    void getByUnknownNameThrows() {
        try (PgResultStream rs = connection.execute("SELECT 1 AS a")) {
            assertTrue(rs.next(), "expected one row");
            assertThrows(PgException.class, () -> rs.currentRow().getString("does_not_exist"));
        }
    }

    @Test
    void metadataStableAcrossIteration() {
        try (PgResultStream rs = connection.execute("SELECT g FROM generate_series(1,3) g")) {
            RowMetadata metadata = rs.metadata();
            assertEquals(1, metadata.columnCount());
            assertEquals("g", metadata.column(1).name());

            int rows = 0;
            while (rs.next()) {
                rows++;
                assertEquals(1, rs.metadata().columnCount());
                assertEquals("g", rs.metadata().column(1).name());
            }
            assertEquals(3, rows);

            assertEquals(1, rs.metadata().columnCount());
            assertEquals("g", rs.metadata().column(1).name());
        }
    }

    @Test
    void zeroRowResultStillHasMetadata() {
        try (PgResultStream rs = connection.execute("SELECT 1 AS only WHERE false")) {
            RowMetadata metadata = rs.metadata();
            assertEquals(1, metadata.columnCount());
            assertEquals("only", metadata.column(1).name());
            assertFalse(rs.next(), "expected no rows");
        }
    }

    @Test
    void singleColumnHelpersAgree() {
        try (PgResultStream rs = connection.execute("SELECT 42 AS answer")) {
            assertTrue(rs.next(), "expected one row");
            assertEquals(42, rs.currentRow().getInt(1));
            assertEquals("42", rs.currentRow().getString("answer"));
        }
    }
}
