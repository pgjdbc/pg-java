package org.postgresql.client.core;

/**
 * The server reported a SQLSTATE class 53 (insufficient resources), such as too many
 * connections, out of memory, or disk full.
 */
public class PgInsufficientResourcesException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgInsufficientResourcesException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
