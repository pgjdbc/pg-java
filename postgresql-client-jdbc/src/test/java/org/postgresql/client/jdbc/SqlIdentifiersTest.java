package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Identifier quoting, which the driver relies on wherever it splices a name into a statement:
 * a cursor name, an updatable result set's generated DML, a schema in {@code search_path}.
 */
class SqlIdentifiersTest {

    @Test
    void quotesAndDoublesEmbeddedQuotes() {
        assertEquals("\"plain\"", SqlIdentifiers.quote("plain"));
        assertEquals("\"we\"\"ird\"", SqlIdentifiers.quote("we\"ird"));
    }

    /** The cases quoting exists for: without it these mean a different name, or do not parse. */
    @Test
    void preservesCaseSpacesAndKeywords() {
        assertEquals("\"MixedCase\"", SqlIdentifiers.quote("MixedCase"));
        assertEquals("\"two words\"", SqlIdentifiers.quote("two words"));
        assertEquals("\"select\"", SqlIdentifiers.quote("select"));
    }
}
