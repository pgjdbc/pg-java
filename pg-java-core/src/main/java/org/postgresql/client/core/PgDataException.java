package org.postgresql.client.core;

/**
 * The server reported a SQLSTATE class 22 (data exception), such as a numeric value
 * out of range, division by zero, or an invalid text representation.
 */
public class PgDataException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgDataException(PgServerMessage serverMessage) {
        super(serverMessage);
    }
}
