package org.postgresql.client.core.internal;

import org.jspecify.annotations.Nullable;

/** The SQLSTATE codes the driver branches on, named so call sites read as policy, not literals. */
public final class SqlStates {

    private SqlStates() {}

    /** {@code 0A000} "cached plan must not change result type": DDL invalidated a cached plan. */
    public static final String CACHED_PLAN_CHANGED = "0A000";

    /**
     * {@code 0A000} feature_not_supported. Same code as {@link #CACHED_PLAN_CHANGED}; named
     * separately because the startup path reads it as "the server refused the requested protocol
     * version", which has nothing to do with plan caching. Only the phase tells them apart.
     */
    public static final String FEATURE_NOT_SUPPORTED = "0A000";

    /** {@code 26000} "prepared statement does not exist": the statement vanished server-side. */
    public static final String PREPARED_STATEMENT_GONE = "26000";

    /** {@code 22000} data exception: fallback for a client-side failure carrying no SQLSTATE. */
    public static final String DATA_EXCEPTION = "22000";

    /**
     * True when an execute failed because the server-side prepared statement or its plan is gone or
     * invalid, so dropping it from the cache and re-preparing can succeed (ADR-0012, N1.21).
     */
    public static boolean invalidatedPreparedStatement(@Nullable String sqlState) {
        return CACHED_PLAN_CHANGED.equals(sqlState) || PREPARED_STATEMENT_GONE.equals(sqlState);
    }
}
