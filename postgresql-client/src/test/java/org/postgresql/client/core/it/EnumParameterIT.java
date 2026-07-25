package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgException;
import org.postgresql.client.core.PgResultStream;

/**
 * Exercises enum user-defined types used as bound parameters and in predicates against a real
 * PostgreSQL started with Testcontainers (ADR-0011, ADR-0003).
 *
 * <p>Where {@code UserDefinedTypesIT} covers decode-only paths, this suite focuses on the parameter
 * direction: a String bound as {@code $1} with a {@code ::enumtype} cast is sent to the server as
 * text and coerced into the enum, so the driver needs no result codec for the enum unless the value
 * is read back as the enum itself. Casts let enums flow through {@code WHERE} and ordering predicates
 * without registering a codec; the dedicated {@link #enumDecodedViaResolveType()} case mirrors
 * {@code UserDefinedTypesIT}'s {@link CoreConnection#resolveType(int)} + {@code getObject(1)} pattern
 * to confirm the enum still decodes to its label String.
 *
 * <p>Each test uses a distinct enum type name (and drops it first) so the shared container stays
 * clean and tests do not collide; a fresh connection is opened per test.
 */
@Timeout(60)
class EnumParameterIT extends AbstractPostgresIT {

    /** Looks up the OID of a type by name via {@code regtype}, on an idle connection. */
    private static int typeOid(CoreConnection c, String typeName) {
        try (PgResultStream rs = c.execute("SELECT '" + typeName + "'::regtype::oid")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1).intValue();
        }
    }

    @Test
    void enumValueAsParameterCastToText() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood1").close();
            c.execute("CREATE TYPE mood1 AS ENUM ('sad','ok','happy')").close();
            // Bind the label as text, cast it to the enum, then read it back as text so no enum
            // result codec is required.
            try (PgResultStream rs = c.execute("SELECT ($1::mood1)::text", List.<Object>of("happy"))) {
                assertTrue(rs.next(), "expected one row");
                assertEquals("happy", rs.currentRow().getString(1));
            }
        }
    }

    @Test
    void enumParameterInWherePredicate() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood2").close();
            c.execute("CREATE TYPE mood2 AS ENUM ('sad','ok','happy')").close();
            c.execute("CREATE TEMP TABLE t_mood2 (m mood2)").close();
            c.execute("INSERT INTO t_mood2 (m) VALUES ('sad'),('happy')").close();
            // The bound parameter is coerced to the enum via the cast and matched in the predicate.
            try (PgResultStream rs =
                    c.execute("SELECT count(*) FROM t_mood2 WHERE m = $1::mood2", List.<Object>of("happy"))) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1L, rs.currentRow().getLong(1).longValue());
            }
        }
    }

    @Test
    void enumOrderingFollowsDeclarationOrder() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood3").close();
            c.execute("CREATE TYPE mood3 AS ENUM ('sad','ok','happy')").close();
            // Enum ordering is declaration order, so 'sad' sorts before 'happy'.
            try (PgResultStream rs = c.execute("SELECT ($1::mood3) < ($2::mood3)", List.<Object>of("sad", "happy"))) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(Boolean.TRUE, rs.currentRow().getBoolean(1));
            }
        }
    }

    @Test
    void enumDecodedViaResolveType() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood4").close();
            c.execute("CREATE TYPE mood4 AS ENUM ('sad','ok','happy')").close();
            // Register the enum codec on the idle connection, then decode the enum value directly.
            // UserTypeCodecs.EnumCodec exposes the label as a String.
            c.resolveType(typeOid(c, "mood4"));
            try (PgResultStream rs = c.execute("SELECT 'ok'::mood4")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals("ok", rs.currentRow().getObject(1));
            }
        }
    }

    @Test
    void invalidEnumValueErrors() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood5").close();
            c.execute("CREATE TYPE mood5 AS ENUM ('sad','ok','happy')").close();
            // A label that is not part of the enum is rejected by the server.
            assertThrows(
                    PgException.class, () -> c.execute("SELECT 'nope'::mood5").close());
        }
    }
}
