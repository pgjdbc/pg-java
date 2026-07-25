package org.postgresql.client.core;

/**
 * A client-side configuration error: an invalid connection URL, property, or
 * combination of options. Has no server message fields.
 */
public class PgConfigurationException extends PgException {

    private static final long serialVersionUID = 1L;

    public PgConfigurationException(String message) {
        super(message);
    }

    public PgConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
