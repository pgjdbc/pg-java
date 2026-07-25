package org.postgresql.client.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ExceptionModelTest {

    private static PgServerMessage serverError(String sqlState, String message) {
        return new PgServerMessage(
                "ERROR", "ERROR", sqlState, message, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null);
    }

    @Test
    void mapsSqlStateClassesToSubtypes() {
        assertInstanceOf(PgConnectionException.class, PgExceptions.fromServerMessage(serverError("08006", "lost")));
        assertInstanceOf(
                PgAuthenticationException.class, PgExceptions.fromServerMessage(serverError("28P01", "bad password")));
        assertInstanceOf(
                PgIntegrityConstraintException.class,
                PgExceptions.fromServerMessage(serverError("23505", "duplicate key")));
        assertInstanceOf(PgSyntaxException.class, PgExceptions.fromServerMessage(serverError("42601", "syntax")));
        assertInstanceOf(
                PgTransactionRollbackException.class,
                PgExceptions.fromServerMessage(serverError("40001", "serialization")));
        assertInstanceOf(
                PgInsufficientResourcesException.class,
                PgExceptions.fromServerMessage(serverError("53300", "too many connections")));
        assertInstanceOf(PgDataException.class, PgExceptions.fromServerMessage(serverError("22012", "div by zero")));
    }

    @Test
    void unknownClassFallsBackToServerException() {
        PgException e = PgExceptions.fromServerMessage(serverError("XX000", "internal error"));
        assertEquals(PgServerException.class, e.getClass());
    }

    @Test
    void nullSqlStateFallsBackToServerException() {
        PgException e = PgExceptions.fromServerMessage(serverError(null, "no sqlstate"));
        assertInstanceOf(PgServerException.class, e);
        assertNull(e.sqlState());
    }

    @Test
    void serverExceptionCarriesFieldsAndMessage() {
        PgException e = PgExceptions.fromServerMessage(serverError("42601", "syntax error at or near"));
        assertEquals("42601", e.sqlState());
        assertEquals("syntax error at or near", e.getMessage());
        assertEquals("ERROR", e.serverMessage().severity());
    }

    @Test
    void allExceptionsAreUnchecked() {
        assertTrue(RuntimeException.class.isAssignableFrom(PgException.class));
    }

    @Test
    void clientSideExceptionsHaveNoServerFields() {
        PgConnectionException e = new PgConnectionException("connection refused");
        assertNull(e.serverMessage());
        assertNull(e.sqlState());
        assertEquals("connection refused", e.getMessage());
    }

    @Test
    void transactionRollbackClassifiesSerializationAndDeadlock() {
        PgTransactionRollbackException serialization =
                (PgTransactionRollbackException) PgExceptions.fromServerMessage(serverError("40001", "x"));
        assertTrue(serialization.isSerializationFailure());
        assertFalse(serialization.isDeadlock());

        PgTransactionRollbackException deadlock =
                (PgTransactionRollbackException) PgExceptions.fromServerMessage(serverError("40P01", "x"));
        assertTrue(deadlock.isDeadlock());
    }

    @Test
    void sqlStateClassExtraction() {
        assertEquals("23", serverError("23505", "x").sqlStateClass());
        assertNull(serverError(null, "x").sqlStateClass());
    }

    @Test
    void noticeWrapsFieldsAndNeverThrows() {
        PgNotice notice = new PgNotice(serverError("00000", "table created"));
        assertEquals("table created", notice.message());
        assertEquals("ERROR", notice.severity());
        assertEquals("00000", notice.sqlState());
    }
}
