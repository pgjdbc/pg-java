package com.jackdb.pgjava.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgServerMessage;
import com.jackdb.pgjava.core.PgTimeoutException;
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

/**
 * Covers the SQLSTATE-class -> {@code java.sql.SQLException} subtype mapping in {@link PgSqlExceptions}
 * and the pluggable {@link SqlExceptionFactory} seam (H3, N4.1).
 */
class PgSqlExceptionsTest {

    @AfterEach
    void clearFactory() {
        PgExceptionFactories.reset();
    }

    private static PgException serverError(String sqlState, String message) {
        return new PgException(new PgServerMessage(
                "ERROR", "ERROR", sqlState, message, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null));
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
        PgExceptionFactories.install(pg -> sentinel);
        // Even an integrity violation, which would normally map to a specific subtype, is delegated.
        assertSame(sentinel, PgSqlExceptions.wrap(serverError("23505", "duplicate key")));
    }

    @Test
    void resetRestoresTheDefaultMapping() {
        PgExceptionFactories.install(pg -> new SQLException("from factory"));
        PgExceptionFactories.reset();
        assertInstanceOf(
                SQLIntegrityConstraintViolationException.class,
                PgSqlExceptions.wrap(serverError("23505", "duplicate key")));
    }
}
