package com.jackdb.pgjava.core;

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
}
