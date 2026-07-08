package org.postgresql.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Covers the pgjdbc connection-property value enums re-exposed by compat. */
class QueryModeEnumsTest {

    @Test
    void preferQueryModeRoundTrips() {
        assertEquals("simple", PreferQueryMode.SIMPLE.value());
        assertEquals("extendedForPrepared", PreferQueryMode.EXTENDED_FOR_PREPARED.value());
        assertEquals(PreferQueryMode.SIMPLE, PreferQueryMode.of("simple"));
        assertEquals(PreferQueryMode.EXTENDED_CACHE_EVERYTHING, PreferQueryMode.of("extendedCacheEverything"));
        // Unknown values default to EXTENDED, matching pgjdbc.
        assertEquals(PreferQueryMode.EXTENDED, PreferQueryMode.of("bogus"));
    }

    @Test
    void escapeSyntaxCallModeRoundTrips() {
        assertEquals("select", EscapeSyntaxCallMode.SELECT.value());
        assertEquals("callIfNoReturn", EscapeSyntaxCallMode.CALL_IF_NO_RETURN.value());
        assertEquals(EscapeSyntaxCallMode.CALL, EscapeSyntaxCallMode.of("call"));
        // Unknown values default to SELECT, matching pgjdbc.
        assertEquals(EscapeSyntaxCallMode.SELECT, EscapeSyntaxCallMode.of("bogus"));
    }

    @Test
    void autoSaveRoundTrips() {
        assertEquals("never", AutoSave.NEVER.value());
        assertEquals("conservative", AutoSave.CONSERVATIVE.value());
        assertEquals(AutoSave.ALWAYS, AutoSave.of("always"));
        assertEquals(AutoSave.ALWAYS, AutoSave.of("ALWAYS"));
        assertThrows(IllegalArgumentException.class, () -> AutoSave.of("bogus"));
    }
}
