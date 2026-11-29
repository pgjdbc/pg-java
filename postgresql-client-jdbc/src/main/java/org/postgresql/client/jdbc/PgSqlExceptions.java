package org.postgresql.client.jdbc;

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
import java.util.List;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgNotice;
import org.postgresql.client.core.PgServerMessage;
import org.postgresql.client.core.PgTimeoutException;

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
        if (t instanceof UnsupportedEscapeException) {
            // A malformed/unsupported JDBC escape is a client SQL error, not a driver bug: surface it
            // as a syntax error (42601), the way pgjdbc reports a bad escape (analysis-013 F8).
            return new SQLSyntaxErrorException(t.getMessage(), "42601", t);
        }
        return new SQLException(t.getMessage(), t);
    }

    private static SQLException fromPgException(PgException pg) {
        // A layer atop the JDBC driver (the pgjdbc compat driver) may install a factory that maps
        // server errors to its own SQLException subtype -- e.g. PSQLException (H3, N4.1).
        SqlExceptionFactory factory = SqlExceptionFactoryRegistry.current();
        if (factory != null) {
            return factory.create(pg);
        }
        if (pg instanceof PgTimeoutException) {
            return new SQLTimeoutException(pg.getMessage(), pg);
        }
        PgServerMessage server = pg.serverMessage();
        String sqlState = pg.sqlState();
        String message = withDetailAndHint(pg.getMessage(), server);
        if (sqlState == null) {
            // A client-side failure (connection, config, protocol) with no SQLSTATE.
            return new SQLNonTransientConnectionException(message, pg);
        }
        // The structured server fields (detail/hint folded above; position/schema/table/column/
        // constraint) remain available with full fidelity via getCause().serverMessage(); we do not
        // attach synthetic setNextException entries, which would corrupt the standard batch idiom of
        // iterating getNextException() (BatchUpdateException uses that chain for real per-row errors).
        return bySqlStateClass(sqlState, message, pg);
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

    /**
     * Folds the server detail and hint into the message (pgjdbc-style) without losing fidelity; the
     * full structured fields (detail/hint plus position/schema/table/column/constraint) remain on the
     * causal {@link PgException} via {@code getCause().serverMessage()}.
     */
    private static String withDetailAndHint(String message, PgServerMessage server) {
        if (server == null || (server.detail() == null && server.hint() == null)) {
            return message;
        }
        StringBuilder sb = new StringBuilder(message == null ? "" : message);
        if (server.detail() != null) {
            sb.append("\n  Detail: ").append(server.detail());
        }
        if (server.hint() != null) {
            sb.append("\n  Hint: ").append(server.hint());
        }
        return sb.toString();
    }

    /** Converts a core notice into a JDBC {@link SQLWarning}. */
    static SQLWarning toWarning(PgNotice notice) {
        return new ServerWarning(notice.message(), notice.sqlState());
    }

    /**
     * A warning the server sent, not one the driver raised, so the reading thread's stack means
     * nothing; and getWarnings can build thousands of them per call.
     */
    private static final class ServerWarning extends SQLWarning {
        private static final long serialVersionUID = 1L;

        ServerWarning(String message, String sqlState) {
            super(message, sqlState);
        }

        @Override
        public Throwable fillInStackTrace() {
            return this;
        }
    }

    /** Chains the notices from index {@code from} onward into a SQLWarning list (null when empty). */
    static SQLWarning toWarningChain(List<PgNotice> notices, int from) {
        SQLWarning head = null;
        SQLWarning tail = null;
        for (int i = Math.max(from, 0); i < notices.size(); i++) {
            SQLWarning warning = toWarning(notices.get(i));
            if (head == null) {
                head = warning;
            } else {
                tail.setNextWarning(warning);
            }
            tail = warning;
        }
        return head;
    }
}
