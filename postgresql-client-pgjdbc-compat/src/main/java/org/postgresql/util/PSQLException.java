package org.postgresql.util;

import java.sql.SQLException;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgServerMessage;

/**
 * The pgjdbc exception type, re-implemented for compatibility with
 * {@code org.postgresql.util.PSQLException}. pgjdbc throws this for essentially every failure, and
 * application/test code routinely does {@code catch (PSQLException e)} and reads
 * {@code e.getServerErrorMessage()}.
 *
 * <p>Extends {@link SQLException} so existing {@code catch (SQLException)} blocks keep working. The
 * compat layer ({@code org.postgresql.Driver}) installs a factory into the pg-java JDBC layer so
 * that server errors surface as instances of this type with their full {@link ServerErrorMessage}
 * attached.
 */
public class PSQLException extends SQLException {

    private static final long serialVersionUID = 1L;

    private final transient ServerErrorMessage serverError;

    public PSQLException(String message, PSQLState state) {
        this(message, state, null);
    }

    public PSQLException(String message, PSQLState state, Throwable cause) {
        super(message, state == null ? null : state.getState(), cause);
        this.serverError = null;
    }

    public PSQLException(ServerErrorMessage serverError) {
        super(serverError.toString(), serverError.getSQLState());
        this.serverError = serverError;
    }

    /**
     * pgjdbc API: when {@code detail} is false (the {@code logServerErrorDetail=false} connection
     * property), the exception message carries only the non-sensitive part of the server error --
     * severity and primary message, without Detail/Hint, which can embed data values.
     */
    public PSQLException(ServerErrorMessage serverError, boolean detail) {
        super(detail ? serverError.toString() : serverError.getNonSensitiveErrorMessage(), serverError.getSQLState());
        this.serverError = serverError;
    }

    private PSQLException(ServerErrorMessage serverError, Throwable cause) {
        super(serverError.toString(), serverError.getSQLState(), cause);
        this.serverError = serverError;
    }

    public PSQLException(String message, String sqlState, Throwable cause) {
        super(message, sqlState, cause);
        this.serverError = null;
    }

    /** The structured server error, or {@code null} for a client-side failure. */
    public ServerErrorMessage getServerErrorMessage() {
        return serverError;
    }

    /**
     * Builds a {@link PSQLException} from a core {@link PgException}, attaching the full server
     * error fields when present. Used by the compat exception factory.
     */
    public static PSQLException from(PgException pg) {
        PgServerMessage server = pg.serverMessage();
        if (server != null) {
            return new PSQLException(new ServerErrorMessage(server), pg);
        }
        // A client-side failure (connection, config, protocol) carrying at most a SQLSTATE string.
        return new PSQLException(pg.getMessage(), pg.sqlState(), pg);
    }
}
