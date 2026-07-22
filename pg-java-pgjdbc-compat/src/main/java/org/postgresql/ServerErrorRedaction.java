package org.postgresql;

import com.jackdb.pgjava.core.PgException;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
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
