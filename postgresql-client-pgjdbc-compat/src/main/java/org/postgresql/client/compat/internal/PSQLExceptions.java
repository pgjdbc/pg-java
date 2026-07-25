package org.postgresql.client.compat.internal;

import java.sql.SQLException;
import java.util.function.Supplier;
import org.postgresql.client.core.PgException;
import org.postgresql.util.PSQLException;

/**
 * Wraps core calls, translating the core's unchecked {@link PgException} into the compat
 * {@link PSQLException} the pgjdbc surface throws. This package is not exported; the helper exists
 * only so the shims (large objects, COPY, PGConnection) do not each repeat the try/catch.
 *
 * <p>Only for pure translations: a shim that must also mutate state on failure (e.g. the copy
 * handles flipping their {@code active} flag) keeps its explicit catch.
 */
public final class PSQLExceptions {

    private PSQLExceptions() {}

    /** Runs {@code body} and returns its value, translating {@link PgException}. */
    public static <T> T call(Supplier<T> body) throws SQLException {
        try {
            return body.get();
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }

    /** Runs {@code body}, translating {@link PgException}. */
    public static void run(Runnable body) throws SQLException {
        try {
            body.run();
        } catch (PgException e) {
            throw PSQLException.from(e);
        }
    }
}
