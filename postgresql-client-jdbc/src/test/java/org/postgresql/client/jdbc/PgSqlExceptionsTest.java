package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLDataException;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLInvalidAuthorizationSpecException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLSyntaxErrorException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransactionRollbackException;
import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgNotice;
import org.postgresql.client.core.PgServerMessage;
import org.postgresql.client.core.PgTimeoutException;

/**
 * Covers the SQLSTATE-class -> {@code java.sql.SQLException} subtype mapping in {@link PgSqlExceptions}
 * and the pluggable {@link SqlExceptionFactory} seam (H3, N4.1).
 */
class PgSqlExceptionsTest {

    @AfterEach
    void clearFactory() {
        SqlExceptionFactoryRegistry.reset();
    }

    private static PgException serverError(String sqlState, String message) {
        return new PgException(new PgServerMessage(
                "ERROR", "ERROR", sqlState, message, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null));
    }

    private static PgException serverErrorWithDetail(
            String sqlState, String message, String detail, String hint, Integer position, String constraint) {
        return new PgException(new PgServerMessage(
                "ERROR",
                "ERROR",
                sqlState,
                message,
                detail,
                hint,
                position,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                constraint,
                null,
                null,
                null));
    }

    @Test
    void detailAndHintAreFoldedIntoMessageNotChained() {
        SQLException e = PgSqlExceptions.wrap(serverErrorWithDetail(
                "23505",
                "duplicate key value violates unique constraint \"t_pkey\"",
                "Key (id)=(1) already exists.",
                "Try a different id.",
                null,
                "t_pkey"));

        // Detail and Hint are folded into the message with fidelity...
        assertTrue(e.getMessage().contains("Detail: Key (id)=(1) already exists."));
        assertTrue(e.getMessage().contains("Hint: Try a different id."));
        // ...and NOT attached as synthetic chained exceptions (which would corrupt the batch idiom).
        assertNull(e.getNextException());
    }

    @Test
    void structuredServerFieldsRemainAccessibleViaCause() {
        SQLException e = PgSqlExceptions.wrap(serverErrorWithDetail("42601", "syntax error", null, null, 12, null));

        // The full structured fields survive on the causal PgException even though they are not
        // rendered into the SQLException message.
        Throwable cause = e.getCause();
        assertInstanceOf(PgException.class, cause);
        PgServerMessage server = ((PgException) cause).serverMessage();
        assertEquals(Integer.valueOf(12), server.position());
    }

    @Test
    void integrityViolationMapsToIntegrityConstraintException() {
        assertInstanceOf(
                SQLIntegrityConstraintViolationException.class,
                PgSqlExceptions.wrap(serverError("23505", "duplicate key")));
    }

    @Test
    void syntaxErrorMapsToSyntaxErrorException() {
        assertInstanceOf(SQLSyntaxErrorException.class, PgSqlExceptions.wrap(serverError("42601", "syntax error")));
    }

    @Test
    void connectionClassMapsToNonTransientConnectionException() {
        assertInstanceOf(
                SQLNonTransientConnectionException.class,
                PgSqlExceptions.wrap(serverError("08006", "connection failure")));
    }

    @Test
    void dataExceptionMapsToDataException() {
        assertInstanceOf(SQLDataException.class, PgSqlExceptions.wrap(serverError("22003", "numeric overflow")));
    }

    @Test
    void serializationFailureMapsToTransactionRollbackException() {
        assertInstanceOf(
                SQLTransactionRollbackException.class,
                PgSqlExceptions.wrap(serverError("40001", "serialization failure")));
    }

    @Test
    void resourceClassesMapToTransientConnectionException() {
        assertInstanceOf(
                SQLTransientConnectionException.class, PgSqlExceptions.wrap(serverError("53200", "out of memory")));
        assertInstanceOf(
                SQLTransientConnectionException.class,
                PgSqlExceptions.wrap(serverError("54001", "statement too complex")));
    }

    @Test
    void invalidAuthorizationMapsToInvalidAuthorizationSpecException() {
        assertInstanceOf(
                SQLInvalidAuthorizationSpecException.class,
                PgSqlExceptions.wrap(serverError("28P01", "password authentication failed")));
    }

    @Test
    void featureNotSupportedMapsToFeatureNotSupportedException() {
        assertInstanceOf(
                SQLFeatureNotSupportedException.class,
                PgSqlExceptions.wrap(serverError("0A000", "feature not supported")));
    }

    @Test
    void unsupportedEscapeMapsToSyntaxErrorException() {
        // An unsupported JDBC escape clause must leave a JDBC call as a SQLException (42601), not as
        // the raw IllegalArgumentException the parser throws internally (analysis-013 F8).
        SQLException e =
                PgSqlExceptions.wrap(new UnsupportedEscapeException("unsupported JDBC escape clause: {limit ...}"));
        assertInstanceOf(SQLSyntaxErrorException.class, e);
        assertEquals("42601", e.getSQLState());
    }

    @Test
    void timeoutMapsToTimeoutException() {
        assertInstanceOf(SQLTimeoutException.class, PgSqlExceptions.wrap(new PgTimeoutException("query timed out")));
    }

    @Test
    void nullSqlStateMapsToNonTransientConnectionException() {
        assertInstanceOf(
                SQLNonTransientConnectionException.class, PgSqlExceptions.wrap(new PgException("socket read failed")));
    }

    @Test
    void unmappedSqlStateClassFallsBackToPlainSqlException() {
        SQLException e = PgSqlExceptions.wrap(serverError("P0001", "raise exception"));
        assertEquals(SQLException.class, e.getClass());
        assertEquals("P0001", e.getSQLState());
    }

    @Test
    void installedFactoryOverridesTheDefaultMapping() {
        SQLException sentinel = new SQLException("from factory");
        SqlExceptionFactoryRegistry.install(pg -> sentinel);
        // Even an integrity violation, which would normally map to a specific subtype, is delegated.
        assertSame(sentinel, PgSqlExceptions.wrap(serverError("23505", "duplicate key")));
    }

    @Test
    void resetRestoresTheDefaultMapping() {
        SqlExceptionFactoryRegistry.install(pg -> new SQLException("from factory"));
        SqlExceptionFactoryRegistry.reset();
        assertInstanceOf(
                SQLIntegrityConstraintViolationException.class,
                PgSqlExceptions.wrap(serverError("23505", "duplicate key")));
    }

    @Test
    void serverWarningsCarryNoStackTrace() {
        PgNotice notice = new PgNotice(new PgServerMessage(
                "WARNING", "WARNING", "01000", "careful", null, null, null, null, null, null, null, null, null, null,
                null, null, null, null));
        java.sql.SQLWarning warning = PgSqlExceptions.toWarning(notice);
        assertEquals("careful", warning.getMessage());
        assertEquals("01000", warning.getSQLState());
        assertEquals(0, warning.getStackTrace().length);
    }
}
