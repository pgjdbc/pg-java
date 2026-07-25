package org.postgresql.client.core;

/** The SQLSTATE codes the driver branches on, named so call sites read as policy, not literals. */
final class SqlStates {

    private SqlStates() {}

    /** {@code 0A000} "cached plan must not change result type": DDL invalidated a cached plan. */
    static final String CACHED_PLAN_CHANGED = "0A000";

    /** {@code 26000} "prepared statement does not exist": the statement vanished server-side. */
    static final String PREPARED_STATEMENT_GONE = "26000";

    /** {@code 22000} data exception: fallback for a client-side failure carrying no SQLSTATE. */
    static final String DATA_EXCEPTION = "22000";

    /**
     * True when an execute failed because the server-side prepared statement or its plan is gone or
     * invalid, so dropping it from the cache and re-preparing can succeed (ADR-0012, N1.21).
     */
    static boolean invalidatedPreparedStatement(String sqlState) {
        return CACHED_PLAN_CHANGED.equals(sqlState) || PREPARED_STATEMENT_GONE.equals(sqlState);
    }
}
