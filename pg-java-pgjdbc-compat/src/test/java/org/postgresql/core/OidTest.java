package org.postgresql.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;

class OidTest {

    @Test
    void wellKnownConstantsHaveTheCatalogValues() {
        assertEquals(16, Oid.BOOL);
        assertEquals(23, Oid.INT4);
        assertEquals(25, Oid.TEXT);
        assertEquals(1043, Oid.VARCHAR);
        assertEquals(0, Oid.UNSPECIFIED);
    }

    @Test
    void refCursorAliasesMatchRefcursor() {
        assertEquals(Oid.REFCURSOR, Oid.REF_CURSOR);
        assertEquals(Oid.REFCURSOR_ARRAY, Oid.REF_CURSOR_ARRAY);
    }

    @Test
    void toStringResolvesKnownAndUnknownOids() {
        assertEquals("BOOL", Oid.toString(Oid.BOOL));
        assertEquals("<unknown:999999>", Oid.toString(999999));
    }

    @Test
    void valueOfAcceptsNamesAndNumbers() throws PSQLException {
        assertEquals(Oid.INT4, Oid.valueOf("INT4"));
        assertEquals(Oid.INT4, Oid.valueOf("int4"));
        assertEquals(42, Oid.valueOf("42"));
    }

    @Test
    void valueOfRejectsUnknownNonNumeric() {
        assertThrows(PSQLException.class, () -> Oid.valueOf("not_a_type"));
    }
}
