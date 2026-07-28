package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Parsing and the CALL-vs-SELECT decision for {@code escapeSyntaxCallMode} (N3.9). */
class EscapeSyntaxCallModeTest {

    @Test
    void parsesThePgjdbcSpellings() {
        assertEquals(EscapeSyntaxCallMode.SELECT, EscapeSyntaxCallMode.fromString("select"));
        assertEquals(EscapeSyntaxCallMode.CALL_IF_NO_RETURN, EscapeSyntaxCallMode.fromString("callIfNoReturn"));
        assertEquals(EscapeSyntaxCallMode.CALL, EscapeSyntaxCallMode.fromString("call"));
    }

    @Test
    void parsingIgnoresCaseAndSurroundingSpace() {
        assertEquals(EscapeSyntaxCallMode.CALL_IF_NO_RETURN, EscapeSyntaxCallMode.fromString("  CALLIFNORETURN "));
        assertEquals(EscapeSyntaxCallMode.CALL_IF_NO_RETURN, EscapeSyntaxCallMode.fromString("call-if-no-return"));
    }

    @Test
    void rejectsAnUnknownValueWithTheAcceptedOnes() {
        PgConfigurationException e =
                assertThrows(PgConfigurationException.class, () -> EscapeSyntaxCallMode.fromString("callAlways"));
        assertTrue(e.getMessage().contains("select, callIfNoReturn or call"), e.getMessage());
    }

    /** SELECT is the default because it is the only form that works before PostgreSQL 11. */
    @Test
    void selectNeverUsesCall() {
        assertFalse(EscapeSyntaxCallMode.SELECT.usesCall(false));
        assertFalse(EscapeSyntaxCallMode.SELECT.usesCall(true));
    }

    /** A procedure has no return value, so the return form is what tells the two kinds apart. */
    @Test
    void callIfNoReturnSplitsOnTheReturnForm() {
        assertTrue(EscapeSyntaxCallMode.CALL_IF_NO_RETURN.usesCall(false));
        assertFalse(EscapeSyntaxCallMode.CALL_IF_NO_RETURN.usesCall(true));
    }

    @Test
    void callAlwaysUsesCall() {
        assertTrue(EscapeSyntaxCallMode.CALL.usesCall(false));
        assertTrue(EscapeSyntaxCallMode.CALL.usesCall(true));
    }

    @Test
    void defaultsToSelect() {
        assertEquals(
                EscapeSyntaxCallMode.SELECT,
                PgConnectionConfig.builder()
                        .host("h")
                        .user("u")
                        .database("d")
                        .build()
                        .escapeSyntaxCallMode());
    }
}
