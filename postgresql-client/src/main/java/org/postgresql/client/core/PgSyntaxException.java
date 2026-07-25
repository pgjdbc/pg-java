package org.postgresql.client.core;

/**
 * The server reported a SQLSTATE class 42 (syntax error or access rule violation),
 * such as a syntax error, undefined column/table, or insufficient privilege.
 */
public class PgSyntaxException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgSyntaxException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
