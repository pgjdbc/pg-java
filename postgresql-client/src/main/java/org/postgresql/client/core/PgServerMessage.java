package org.postgresql.client.core;

import java.io.Serializable;
import org.jspecify.annotations.Nullable;

/**
 * The full set of fields carried by a PostgreSQL {@code ErrorResponse} or
 * {@code NoticeResponse}, surfaced with fidelity (ADR-0007, ADR-0008 principle 8).
 * Used both as the payload of a {@link PgException} and of a {@link PgNotice}. Every
 * field is optional and may be {@code null}.
 */
public record PgServerMessage(
        @Nullable String severity,
        @Nullable String severityNonLocalized,
        @Nullable String sqlState,
        @Nullable String message,
        @Nullable String detail,
        @Nullable String hint,
        @Nullable Integer position,
        @Nullable Integer internalPosition,
        @Nullable String internalQuery,
        @Nullable String where,
        @Nullable String schema,
        @Nullable String table,
        @Nullable String column,
        @Nullable String dataTypeName,
        @Nullable String constraint,
        @Nullable String file,
        @Nullable String line,
        @Nullable String routine)
        implements Serializable {

    /** The SQLSTATE class (first two characters), or {@code null} if no SQLSTATE is present. */
    public @Nullable String sqlStateClass() {
        return sqlState == null || sqlState.length() < 2 ? null : sqlState.substring(0, 2);
    }
}
