package org.postgresql.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgServerMessage;

class PSQLExceptionTest {

    private static PgServerMessage serverMessage(String sqlState, String message) {
        return new PgServerMessage(
                "ERROR",
                "ERROR",
                sqlState,
                message,
                "the detail",
                "the hint",
                7,
                null,
                null,
                null,
                null,
                "t",
                "c",
                null,
                "t_pkey",
                null,
                null,
                null);
    }

    @Test
    void isASqlException() {
        assertInstanceOf(SQLException.class, new PSQLException("boom", PSQLState.CONNECTION_FAILURE));
    }

    @Test
    void carriesSqlStateFromPsqlState() {
        PSQLException e = new PSQLException("dup", PSQLState.UNIQUE_VIOLATION);
        assertEquals("23505", e.getSQLState());
        assertNull(e.getServerErrorMessage());
    }

    @Test
    void fromServerErrorPopulatesServerErrorMessage() {
        PgException pg = new PgException(serverMessage("23505", "duplicate key"));
        PSQLException e = PSQLException.from(pg);

        assertEquals("23505", e.getSQLState());
        ServerErrorMessage server = e.getServerErrorMessage();
        assertEquals("duplicate key", server.getMessage());
        assertEquals("the detail", server.getDetail());
        assertEquals("the hint", server.getHint());
        assertEquals(7, server.getPosition());
        assertEquals("t_pkey", server.getConstraint());
        assertSame(pg, e.getCause());
    }

    @Test
    void fromClientFailureHasNoServerError() {
        PgException pg = new PgException("connection refused");
        PSQLException e = PSQLException.from(pg);
        assertNull(e.getServerErrorMessage());
        assertSame(pg, e.getCause());
    }

    @Test
    void connectionErrorClassification() {
        org.junit.jupiter.api.Assertions.assertTrue(PSQLState.isConnectionError("08006"));
        org.junit.jupiter.api.Assertions.assertTrue(PSQLState.isConnectionError(null));
        org.junit.jupiter.api.Assertions.assertEquals("23505", PSQLState.UNIQUE_VIOLATION.getState());
    }
}
