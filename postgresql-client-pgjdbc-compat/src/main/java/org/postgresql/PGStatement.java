package org.postgresql;

import java.sql.SQLException;

/**
 * The pgjdbc vendor extension interface for statements (N4.3), signature-compatible with
 * {@code org.postgresql.PGStatement}. Statements created through the compat {@link Driver}
 * implement it, and {@code statement.unwrap(PGStatement.class)} returns it.
 *
 * <p>The infinity constants are the {@link java.sql.Timestamp#Timestamp(long)} /
 * {@link java.sql.Date#Date(long)} millisecond values pgjdbc uses to represent PostgreSQL's
 * {@code infinity} / {@code -infinity}.
 *
 * <p>Server-side preparation in the pg-java driver is governed by the connection's prepared
 * statement cache, not per statement. The prepare-threshold accessors here are source- and
 * read-back-compatible (a set value is remembered and returned) but do not change when the
 * underlying driver actually prepares; see the compat module docs for the divergence.
 */
public interface PGStatement {

    long DATE_POSITIVE_INFINITY = 9223372036825200000L;
    long DATE_NEGATIVE_INFINITY = -9223372036832400000L;
    long DATE_POSITIVE_SMALLER_INFINITY = 185543533774800000L;
    long DATE_NEGATIVE_SMALLER_INFINITY = -185543533774800000L;

    /**
     * The OID of the last inserted row, when the (pre-PostgreSQL 12) table had OIDs. The pg-java
     * driver does not track row OIDs, so this is always {@code 0}, matching pgjdbc's value for
     * tables without OIDs.
     */
    long getLastOID() throws SQLException;

    /** @deprecated pgjdbc's alias for a prepare threshold of {@code 1} ({@code true}) or {@code 0}. */
    @Deprecated
    void setUseServerPrepare(boolean flag) throws SQLException;

    /** Whether this statement is eligible for server-side preparation (threshold nonzero). */
    boolean isUseServerPrepare();

    void setPrepareThreshold(int threshold) throws SQLException;

    int getPrepareThreshold();

    /** Adaptive fetch sizing is not implemented by the pg-java driver; always throws. */
    void setAdaptiveFetch(boolean adaptiveFetch);

    /** Adaptive fetch sizing is not implemented by the pg-java driver; always {@code false}. */
    boolean getAdaptiveFetch();
}
