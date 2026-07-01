package com.jackdb.pgjava.jdbc;

import com.jackdb.pgjava.core.PgException;
import com.jackdb.pgjava.core.PgNotice;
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
import java.sql.SQLWarning;

/**
 * Maps the core {@link PgException} hierarchy onto the {@code java.sql} exception tree (C23.10).
 *
 * <p>The native API throws unchecked exceptions (ADR-0007); the JDBC boundary converts them to the
 * checked {@link SQLException} subtype that matches the SQLSTATE class, so JDBC callers branch on
 * the standard types. Server notices become {@link SQLWarning}s on a separate, non-throwing channel.
 */
final class PgSqlExceptions {

    private PgSqlExceptions() {}

    /** Converts any throwable raised by a core call into a {@link SQLException}. */
    static SQLException wrap(Throwable t) {
        if (t instanceof SQLException sql) {
            return sql;
        }
        if (t instanceof PgException pg) {
            return fromPgException(pg);
        }
        return new SQLException(t.getMessage(), t);
    }

    private static SQLException fromPgException(PgException pg) {
        // A layer atop the JDBC driver (the pgjdbc compat driver) may install a factory that maps
        // server errors to its own SQLException subtype -- e.g. PSQLException (H3, N4.1).
        SqlExceptionFactory factory = PgExceptionFactories.current();
        if (factory != null) {
            return factory.create(pg);
        }
        if (pg instanceof PgTimeoutException) {
            return new SQLTimeoutException(pg.getMessage(), pg);
        }
        PgServerMessage server = pg.serverMessage();
        String sqlState = pg.sqlState();
        String message = pg.getMessage();
        if (sqlState == null) {
            // A client-side failure (connection, config, protocol) with no SQLSTATE.
            return new SQLNonTransientConnectionException(message, pg);
        }
        SQLException mapped = bySqlStateClass(sqlState, message, pg);
        if (server != null) {
            attachDetail(mapped, server);
        }
        return mapped;
    }

    /** Selects the SQLException subtype from the two-character SQLSTATE class. */
    private static SQLException bySqlStateClass(String sqlState, String message, Throwable cause) {
        String cls = sqlState.length() >= 2 ? sqlState.substring(0, 2) : sqlState;
        return switch (cls) {
            case "08" -> new SQLNonTransientConnectionException(message, sqlState, cause);
            case "28" -> new SQLInvalidAuthorizationSpecException(message, sqlState, cause);
            case "22" -> new SQLDataException(message, sqlState, cause);
            case "23" -> new SQLIntegrityConstraintViolationException(message, sqlState, cause);
            case "40" -> new SQLTransactionRollbackException(message, sqlState, cause);
            case "42", "26", "2B", "3D", "3F" -> new SQLSyntaxErrorException(message, sqlState, cause);
            case "53", "54", "58" -> new SQLTransientConnectionException(message, sqlState, cause);
            case "0A" -> new SQLFeatureNotSupportedException(message, sqlState, cause);
            default -> new SQLException(message, sqlState, cause);
        };
    }

    /** Appends the structured server detail/hint/position to the exception message-chain, if present. */
    private static void attachDetail(SQLException exception, PgServerMessage server) {
        if (server.detail() != null) {
            exception.setNextException(new SQLException("Detail: " + server.detail(), server.sqlState()));
        }
        if (server.hint() != null) {
            exception.setNextException(new SQLException("Hint: " + server.hint(), server.sqlState()));
        }
    }

    /** Converts a core notice into a JDBC {@link SQLWarning}. */
    static SQLWarning toWarning(PgNotice notice) {
        return new SQLWarning(notice.message(), notice.sqlState());
    }
}
