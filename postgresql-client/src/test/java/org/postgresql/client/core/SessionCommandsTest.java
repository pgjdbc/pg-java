package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SessionCommandsTest {

    @Test
    void setAndResetOfSearchPathAreDetected() {
        assertTrue(SessionCommands.invalidatesStatementCache("SET search_path TO a"));
        assertTrue(SessionCommands.invalidatesStatementCache("set  SEARCH_PATH = a, b"));
        assertTrue(SessionCommands.invalidatesStatementCache("SET LOCAL search_path TO a"));
        assertTrue(SessionCommands.invalidatesStatementCache("SET SESSION search_path TO a"));
        assertTrue(SessionCommands.invalidatesStatementCache("RESET search_path"));
    }

    @Test
    void resetAllAndDiscardAreDetected() {
        assertTrue(SessionCommands.invalidatesStatementCache("RESET ALL"));
        assertTrue(SessionCommands.invalidatesStatementCache("reset all"));
        assertTrue(SessionCommands.invalidatesStatementCache("DISCARD ALL"));
        assertTrue(SessionCommands.invalidatesStatementCache("DISCARD PLANS"));
        assertTrue(SessionCommands.invalidatesStatementCache("discard temp"));
    }

    @Test
    void deallocateAllIsDetectedButSpecificDeallocateIsNot() {
        // DEALLOCATE ALL drops every server statement the cache points at (A12-M10).
        assertTrue(SessionCommands.invalidatesStatementCache("DEALLOCATE ALL"));
        assertTrue(SessionCommands.invalidatesStatementCache("deallocate all"));
        assertTrue(SessionCommands.invalidatesStatementCache("/* c */ DEALLOCATE PREPARE ALL"));
        // A DEALLOCATE of a specific name cannot name a driver-internal statement.
        assertFalse(SessionCommands.invalidatesStatementCache("DEALLOCATE my_stmt"));
        assertFalse(SessionCommands.invalidatesStatementCache("deallocate prepare my_stmt"));
    }

    @Test
    void leadingCommentsAndWhitespaceAreSkipped() {
        assertTrue(SessionCommands.invalidatesStatementCache("/* c */ SET search_path TO x"));
        assertTrue(SessionCommands.invalidatesStatementCache("-- c\nRESET ALL"));
        assertTrue(SessionCommands.invalidatesStatementCache("  /* a /* nested */ b */ DISCARD ALL"));
        assertTrue(SessionCommands.invalidatesStatementCache("\n\t SET search_path='s'"));
    }

    @Test
    void unrelatedCommandsAreNotDetected() {
        assertFalse(SessionCommands.invalidatesStatementCache("SELECT 1"));
        assertFalse(SessionCommands.invalidatesStatementCache("SET statement_timeout = 0"));
        assertFalse(SessionCommands.invalidatesStatementCache("RESET statement_timeout"));
        assertFalse(SessionCommands.invalidatesStatementCache("UPDATE t SET search_path = 1"));
        assertFalse(SessionCommands.invalidatesStatementCache("SELECT 'SET search_path'"));
        assertFalse(SessionCommands.invalidatesStatementCache("INSERT INTO t VALUES (1)"));
        assertFalse(SessionCommands.invalidatesStatementCache(""));
        assertFalse(SessionCommands.invalidatesStatementCache("   "));
    }

    @Test
    void typeAffectingDdlAndDiscardInvalidateTypeCache() {
        assertTrue(SessionCommands.invalidatesTypeCache("ALTER TYPE mood ADD ATTRIBUTE z int"));
        assertTrue(SessionCommands.invalidatesTypeCache("drop type mood"));
        assertTrue(SessionCommands.invalidatesTypeCache("DROP DOMAIN posint"));
        assertTrue(SessionCommands.invalidatesTypeCache("alter domain posint drop constraint c"));
        assertTrue(SessionCommands.invalidatesTypeCache("DISCARD ALL"));
        assertTrue(SessionCommands.invalidatesTypeCache("/* c */ ALTER TYPE mood RENAME TO m2"));
    }

    /**
     * The leading keyword must match as a whole word. The detector compares the word's bounds
     * against a constant in place rather than materializing it (N5.7), so a longer identifier that
     * merely starts with a keyword must not match -- the failure mode a naive {@code startsWith}
     * would have.
     */
    @Test
    void keywordsMatchOnlyAsWholeWords() {
        assertFalse(SessionCommands.invalidatesStatementCache("SETTINGS search_path"));
        assertFalse(SessionCommands.invalidatesStatementCache("RESETTER all"));
        assertFalse(SessionCommands.invalidatesStatementCache("DISCARDED all"));
        assertFalse(SessionCommands.invalidatesStatementCache("DEALLOCATED all"));
        assertFalse(SessionCommands.invalidatesTypeCache("DROPPED type mood"));
        assertFalse(SessionCommands.invalidatesTypeCache("ALTERED type mood"));
        assertFalse(SessionCommands.invalidatesTypeCache("DROP typeset x"));
        assertFalse(SessionCommands.invalidatesTypeCache("ALTER domains x"));
        // ...and the genuine forms still match, so the boundary check is not simply rejecting all.
        assertTrue(SessionCommands.invalidatesStatementCache("RESET ALL"));
        assertTrue(SessionCommands.invalidatesTypeCache("DROP TYPE mood"));
    }

    /** Case-insensitivity survives the in-place comparison, in the keyword and in search_path. */
    @Test
    void keywordMatchingIsCaseInsensitive() {
        assertTrue(SessionCommands.invalidatesStatementCache("sEt SeArCh_PaTh TO a"));
        assertTrue(SessionCommands.invalidatesStatementCache("ReSeT AlL"));
        assertTrue(SessionCommands.invalidatesStatementCache("DeAlLoCaTe PrEpArE aLl"));
        assertTrue(SessionCommands.invalidatesTypeCache("aLtEr TyPe mood ADD ATTRIBUTE z int"));
        assertTrue(SessionCommands.invalidatesTypeCache("DrOp DoMaIn posint"));
    }

    /** A statement that is nothing but trivia has no leading word; the scanners must not run off it. */
    @Test
    void trailingTriviaAndEmptyWordsAreHandled() {
        assertFalse(SessionCommands.invalidatesStatementCache("-- only a comment"));
        assertFalse(SessionCommands.invalidatesStatementCache("/* unterminated"));
        assertFalse(SessionCommands.invalidatesTypeCache("/* unterminated"));
        assertFalse(SessionCommands.invalidatesStatementCache("SET"));
        assertFalse(SessionCommands.invalidatesStatementCache("RESET"));
        assertFalse(SessionCommands.invalidatesStatementCache("DEALLOCATE"));
        assertFalse(SessionCommands.invalidatesTypeCache("DROP"));
        assertFalse(SessionCommands.invalidatesTypeCache("ALTER  "));
    }

    @Test
    void unrelatedCommandsDoNotInvalidateTypeCache() {
        assertFalse(SessionCommands.invalidatesTypeCache("SELECT 1"));
        assertFalse(SessionCommands.invalidatesTypeCache("ALTER TABLE t ADD COLUMN c int"));
        assertFalse(SessionCommands.invalidatesTypeCache("DROP TABLE t"));
        assertFalse(SessionCommands.invalidatesTypeCache("CREATE TYPE mood AS ENUM ('a')"));
        assertFalse(SessionCommands.invalidatesTypeCache("SET search_path TO a"));
        assertFalse(SessionCommands.invalidatesTypeCache(""));
    }
}
