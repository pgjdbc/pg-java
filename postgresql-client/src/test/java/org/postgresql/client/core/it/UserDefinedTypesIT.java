package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgComposite;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * Decodes user-defined types (enum, domain, composite) from a real PostgreSQL (ADR-0011, ADR-0003).
 *
 * <p>Unlike built-in types, user-defined types carry per-database dynamic OIDs that the driver does
 * not know up front, so a codec must be registered before a column of that type can be decoded. Each
 * test creates its type, looks up its OID via {@code regtype}, calls {@link CoreConnection#resolveType(int)}
 * while the connection is idle to register a codec, and only then runs the query and reads with
 * {@code getObject(1)}. The decoded Java shapes mirror {@code UserTypeCodecs}: an enum decodes to its
 * label String, a domain decodes exactly as its base type, and a composite decodes to a
 * {@code PgComposite} carrying the type name and the ordered field values.
 *
 * <p>Each test uses distinct type names (and drops them first) so the shared container stays clean and
 * tests do not collide. A fresh connection is opened per test.
 */
@Timeout(60)
class UserDefinedTypesIT extends AbstractPostgresIT {

    /** Looks up the OID of a type by name via {@code regtype}, on an idle connection. */
    private static int typeOid(CoreConnection c, String typeName) {
        try (PgResultStream rs = c.execute("SELECT '" + typeName + "'::regtype::oid")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1).intValue();
        }
    }

    /** Resolves a type's codec then decodes the single value produced by {@code sql} via getObject(1). */
    private static Object resolveAndSelect(CoreConnection c, String typeName, String sql) {
        c.resolveType(typeOid(c, typeName));
        try (PgResultStream rs = c.execute(sql)) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getObject(1);
        }
    }

    @Test
    void enumDecodes() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood_enum").close();
            c.execute("CREATE TYPE mood_enum AS ENUM ('sad','ok','happy')").close();
            // UserTypeCodecs.EnumCodec exposes the label as a String.
            assertEquals("happy", resolveAndSelect(c, "mood_enum", "SELECT 'happy'::mood_enum"));
        }
    }

    @Test
    void enumArrayOrMultipleValues() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood_multi").close();
            c.execute("CREATE TYPE mood_multi AS ENUM ('sad','ok','happy')").close();
            c.resolveType(typeOid(c, "mood_multi"));
            try (PgResultStream rs = c.execute("SELECT 'sad'::mood_multi, 'ok'::mood_multi")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals("sad", rs.currentRow().getObject(1));
                assertEquals("ok", rs.currentRow().getObject(2));
            }
        }
    }

    @Test
    void domainDecodesAsBaseType() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP DOMAIN IF EXISTS posint").close();
            c.execute("CREATE DOMAIN posint AS int4 CHECK (VALUE > 0)").close();
            // UserTypeCodecs.DomainCodec delegates to the int4 base codec, yielding an Integer.
            assertEquals(5, resolveAndSelect(c, "posint", "SELECT 5::posint"));
        }
    }

    @Test
    void compositeDecodes() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS point2d").close();
            c.execute("CREATE TYPE point2d AS (x int4, y int4)").close();
            // UserTypeCodecs.CompositeCodec decodes the record text format to a PgComposite: the
            // catalog type name plus the field values, each decoded by its field codec (int4 ->
            // Integer), in order.
            Object decoded = resolveAndSelect(c, "point2d", "SELECT ROW(3,4)::point2d");
            assertEquals(new PgComposite("point2d", List.of(3, 4)), decoded);
        }
    }

    @Test
    void userDefinedEnumArrayDecodes() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood_arr CASCADE").close();
            c.execute("CREATE TYPE mood_arr AS ENUM ('sad','ok','happy')").close();
            // Resolving the array type registers both the enum element codec and the array codec over
            // it (A7-F3), so the array literal decodes to a List of enum-label Strings, not raw text.
            assertEquals(
                    List.of("sad", "ok"), resolveAndSelect(c, "mood_arr[]", "SELECT ARRAY['sad','ok']::mood_arr[]"));
        }
    }

    @Test
    void userDefinedCompositeArrayDecodes() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS pt_arr CASCADE").close();
            c.execute("CREATE TYPE pt_arr AS (x int4, y int4)").close();
            Object decoded = resolveAndSelect(c, "pt_arr[]", "SELECT ARRAY[ROW(1,2)::pt_arr, ROW(3,4)::pt_arr]");
            assertEquals(
                    List.of(new PgComposite("pt_arr", List.of(1, 2)), new PgComposite("pt_arr", List.of(3, 4))),
                    decoded);
        }
    }

    @Test
    void alterTypeInvalidatesCompositeCache() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS pt_evolve CASCADE").close();
            c.execute("CREATE TYPE pt_evolve AS (x int4)").close();
            assertEquals(
                    new PgComposite("pt_evolve", List.of(1)),
                    resolveAndSelect(c, "pt_evolve", "SELECT ROW(1)::pt_evolve"));

            // ALTER TYPE ADD ATTRIBUTE keeps the OID but changes the field list; the type cache must
            // re-describe so the second decode sees both fields instead of reusing the stale
            // single-field composite codec (A7-F4). The DDL runs on this connection, so the cache is
            // invalidated automatically at submission time.
            c.execute("ALTER TYPE pt_evolve ADD ATTRIBUTE y int4").close();
            assertEquals(
                    new PgComposite("pt_evolve", List.of(1, 2)),
                    resolveAndSelect(c, "pt_evolve", "SELECT ROW(1,2)::pt_evolve"));
        }
    }

    @Test
    void nullUserType() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS mood_null").close();
            c.execute("CREATE TYPE mood_null AS ENUM ('sad','ok','happy')").close();
            assertNull(resolveAndSelect(c, "mood_null", "SELECT NULL::mood_null"));
        }
    }
}
