package org.postgresql.client.core;

import java.io.Serializable;

/**
 * The full set of fields carried by a PostgreSQL {@code ErrorResponse} or
 * {@code NoticeResponse}, surfaced with fidelity (ADR-0007, ADR-0008 principle 8).
 * Used both as the payload of a {@link PgException} and of a {@link PgNotice}. Every
 * field is optional and may be {@code null}.
 */
public record PgServerMessage(
        String severity,
        String severityNonLocalized,
        String sqlState,
        String message,
        String detail,
        String hint,
        Integer position,
        Integer internalPosition,
        String internalQuery,
        String where,
        String schema,
        String table,
        String column,
        String dataTypeName,
        String constraint,
        String file,
        String line,
        String routine)
        implements Serializable {

    /** The SQLSTATE class (first two characters), or {@code null} if no SQLSTATE is present. */
    public String sqlStateClass() {
        return sqlState == null || sqlState.length() < 2 ? null : sqlState.substring(0, 2);
    }
}
