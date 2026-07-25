package org.postgresql.client.core;

/**
 * Maps a server error to the appropriate {@link PgException} subtype based on its
 * SQLSTATE class, so callers branch on type rather than matching strings (ADR-0007).
 */
public final class PgExceptions {

    private PgExceptions() {}

    /**
     * Selects and constructs the {@link PgException} subtype for a server error message
     * by its SQLSTATE class, falling back to {@link PgServerException}.
     */
    public static PgException fromServerMessage(PgServerMessage serverMessage) {
        String sqlStateClass = serverMessage.sqlStateClass();
        if (sqlStateClass == null) {
            return new PgServerException(serverMessage);
        }
        return switch (sqlStateClass) {
            case "08" -> new PgConnectionException(serverMessage);
            case "28" -> new PgAuthenticationException(serverMessage);
            case "23" -> new PgIntegrityConstraintException(serverMessage);
            case "42" -> new PgSyntaxException(serverMessage);
            case "40" -> new PgTransactionRollbackException(serverMessage);
            case "53" -> new PgInsufficientResourcesException(serverMessage);
            case "22" -> new PgDataException(serverMessage);
            default -> new PgServerException(serverMessage);
        };
    }
}
