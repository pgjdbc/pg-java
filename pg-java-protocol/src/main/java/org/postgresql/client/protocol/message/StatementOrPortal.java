package org.postgresql.client.protocol.message;

/**
 * The target kind for {@code Describe} and {@code Close}: a prepared statement ('S')
 * or a portal ('P').
 */
public enum StatementOrPortal {
    STATEMENT((byte) 'S'),
    PORTAL((byte) 'P');

    private final byte code;

    StatementOrPortal(byte code) {
        this.code = code;
    }

    public byte code() {
        return code;
    }
}
