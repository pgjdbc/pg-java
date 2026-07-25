package org.postgresql.client.core.internal;

import org.postgresql.client.core.StringType;
import org.postgresql.client.protocol.Oids;

/**
 * Resolves the PostgreSQL type OID to declare for a query parameter (ADR-0011). Used by the
 * extended-protocol parameter encoder (Phase 11); defined here with the type system so the
 * policy lives in one place.
 *
 * <p>An untyped NULL is always sent as the unspecified OID so the server infers it from context.
 * A String parameter follows the configured {@link StringType}: {@code varchar} by default, or
 * unspecified when the application binds Strings to non-text columns without an explicit cast.
 */
public final class ParameterTyping {

    private ParameterTyping() {}

    /** The OID to declare for an untyped NULL parameter (unspecified, server-inferred). */
    public static final int UNTYPED_NULL_OID = Oids.UNSPECIFIED;

    /** The OID to declare for a String parameter under the {@link StringType} policy. */
    public static int stringParameterOid(StringType stringType) {
        return stringType == StringType.UNSPECIFIED ? Oids.UNSPECIFIED : Oids.VARCHAR;
    }
}
