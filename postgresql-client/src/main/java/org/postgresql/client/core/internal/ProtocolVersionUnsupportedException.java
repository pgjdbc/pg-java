package org.postgresql.client.core.internal;

import org.postgresql.client.core.PgConnectionException;
import org.postgresql.client.core.PgServerMessage;

/**
 * The server refused the requested protocol minor version outright, without offering a
 * {@code NegotiateProtocolVersion} downgrade (ADR-0004).
 *
 * <p>Internal control flow, not a user-facing failure: {@code PgConnections} catches it and
 * reconnects at protocol 3.0, and the caller sees either a working connection or whatever the
 * retry failed with. It only escapes if the retry itself fails for an unrelated reason -- so it
 * extends {@link PgConnectionException} and carries the server's message, rather than being a
 * bare marker that would surface as something inexplicable.
 *
 * <p>Reachable only on PostgreSQL 9.1 and 9.2: {@code NegotiateProtocolVersion} arrived in 9.3,
 * and every server from there on downgrades in-band instead of erroring.
 */
public final class ProtocolVersionUnsupportedException extends PgConnectionException {

    private static final long serialVersionUID = 1L;

    ProtocolVersionUnsupportedException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
