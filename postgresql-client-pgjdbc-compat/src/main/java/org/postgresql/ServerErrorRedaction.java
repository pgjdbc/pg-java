package org.postgresql;

import java.sql.BatchUpdateException;
import java.sql.SQLException;
import org.postgresql.client.core.PgException;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/**
 * Applies the {@code logServerErrorDetail=false} connection property (pgjdbc semantics): the
 * exception <em>message</em> must not carry the potentially-sensitive server Detail/Hint fields
 * (which embed data values, e.g. a duplicate key's value). The property is per-connection while the
 * compat exception factory is JVM-global, so the redaction happens where per-connection state
 * lives: the vendor proxies rebuild an outgoing exception before rethrowing it.
 *
 * <p>Message-level redaction only: the structured {@link ServerErrorMessage} stays attached (as
 * before), and callers that read it explicitly still see the full fields.
 */
final class ServerErrorRedaction {

    private ServerErrorRedaction() {}

    /**
     * Shapes an outgoing exception the way the pgjdbc surface presents it: a plain
     * {@link SQLException} (a driver-side validation/argument error carrying no subtype semantics)
     * is retyped as {@link PSQLException} -- pgjdbc's universal exception type, which its callers
     * catch directly -- and, when {@code redactServerErrors} is set, sensitive server message parts
     * are stripped (see {@link #redact}). Typed {@code java.sql} subclasses pass through unchanged.
     */
    static SQLException shape(SQLException e, boolean redactServerErrors) {
        SQLException shaped = e;
        if (shaped.getClass() == SQLException.class) {
            shaped = new PSQLException(shaped.getMessage(), shaped.getSQLState(), shaped);
        }
        return redactServerErrors ? redact(shaped) : shaped;
    }

    /** Rebuilds {@code e} without sensitive message parts, or returns it unchanged when not needed. */
    static SQLException redact(SQLException e) {
        if (e instanceof PSQLException p && p.getServerErrorMessage() != null) {
            PSQLException redacted = new PSQLException(p.getServerErrorMessage(), false);
            if (e.getCause() != null) {
                redacted.initCause(e.getCause());
            }
            return redacted;
        }
        if (e instanceof BatchUpdateException b
                && b.getCause() instanceof PgException pg
                && pg.serverMessage() != null) {
            return new BatchUpdateException(
                    new ServerErrorMessage(pg.serverMessage()).getNonSensitiveErrorMessage(),
                    b.getSQLState(),
                    0,
                    b.getLargeUpdateCounts(),
                    pg);
        }
        return e;
    }
}
