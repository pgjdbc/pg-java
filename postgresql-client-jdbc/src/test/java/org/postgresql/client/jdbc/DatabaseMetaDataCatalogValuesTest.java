package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

/**
 * Catalog values the metadata methods decode come from the server; null or malformed ones must
 * not escape as NullPointerException or NumberFormatException.
 */
class DatabaseMetaDataCatalogValuesTest {

    @Test
    void nullRelkindAndRuleFallBackToTheDefaults() {
        assertEquals("TABLE", PgDatabaseMetaData.tableType(null, "public"));
        assertEquals(DatabaseMetaData.importedKeyNoAction, PgDatabaseMetaData.foreignKeyRule(null));
    }

    @Test
    void oidsAboveTheSignedRangeParse() throws SQLException {
        // OIDs are unsigned; 3000000000 is a real OID on a long-lived cluster.
        assertArrayEquals(new int[] {23, (int) 3000000000L}, PgDatabaseMetaData.parseOidVector("23 3000000000"));
        assertArrayEquals(new int[] {(int) 3000000000L}, PgDatabaseMetaData.parseIntArrayLiteral("{3000000000}"));
    }

    @Test
    void malformedOidsAreSqlExceptions() {
        assertThrows(SQLException.class, () -> PgDatabaseMetaData.parseOidVector("23 x"));
        assertThrows(SQLException.class, () -> PgDatabaseMetaData.parseIntArrayLiteral("{23,x}"));
    }
}
