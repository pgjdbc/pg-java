package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Covers the nesting-aware tokenizer the geometric types parse with. */
class PGtokenizerTest {

    @Test
    void splitsOnDelimiterOutsideNesting() {
        PGtokenizer t = new PGtokenizer("a,b,c", ',');
        assertEquals(3, t.getSize());
        assertEquals("b", t.getToken(1));
    }

    @Test
    void parenthesesProtectTheDelimiter() {
        PGtokenizer t = new PGtokenizer("(1,2),(3,4)", ',');
        assertEquals(2, t.getSize());
        assertEquals("(1,2)", t.getToken(0));
        assertEquals("(3,4)", t.getToken(1));
    }

    @Test
    void quotesProtectEverythingIncludingBrackets() {
        PGtokenizer t = new PGtokenizer("\"a,(b\",c", ',');
        assertEquals(2, t.getSize());
        assertEquals("\"a,(b\"", t.getToken(0));
        assertEquals("c", t.getToken(1));
    }

    @Test
    void trailingDelimiterYieldsEmptyToken() {
        PGtokenizer t = new PGtokenizer("a,b,", ',');
        assertEquals(3, t.getSize());
        assertEquals("", t.getToken(2));
    }

    @Test
    void nestedTokenizationAndTrimHelpers() {
        PGtokenizer t = new PGtokenizer("((1,2),(3,4))", ',');
        assertEquals(1, t.getSize());
        PGtokenizer inner = new PGtokenizer(PGtokenizer.removePara(t.getToken(0)), ',');
        assertEquals(2, inner.getSize());
        assertEquals("(1,2)", inner.getToken(0));

        assertEquals("x", PGtokenizer.removeBox("[x]"));
        assertEquals("x", PGtokenizer.removeAngle("<x>"));
        assertEquals("x", PGtokenizer.removeCurlyBrace("{x}"));
    }
}
