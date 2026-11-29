package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.PgComposite;
import org.postgresql.client.core.PgConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;

/**
 * The driver's own catalog queries must not run an operator or function that a search_path schema
 * supplies with an exact signature match pg_catalog lacks. Each shadowing object raises, so a
 * query that resolved to it fails the test.
 */
@Timeout(60)
class SearchPathShadowingIT extends AbstractPostgresIT {

    private static PgConnection shadowedConnection(String schema) {
        PgConnection c = PgConnections.connect(connectionConfig().build());
        c.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE").close();
        c.execute("CREATE SCHEMA " + schema).close();
        c.execute("SET search_path = " + schema + ", public").close();
        c.execute("CREATE FUNCTION " + schema + ".shadow_eq(oid, int4) RETURNS bool LANGUAGE plpgsql"
                        + " AS $$BEGIN RAISE EXCEPTION 'shadowing operator ran'; END$$")
                .close();
        c.execute("CREATE OPERATOR " + schema + ".= (LEFTARG = oid, RIGHTARG = int4, PROCEDURE = " + schema
                        + ".shadow_eq)")
                .close();
        c.execute("CREATE FUNCTION " + schema + ".set_config(text, varchar, bool) RETURNS text"
                        + " LANGUAGE plpgsql AS $$BEGIN RAISE EXCEPTION 'shadowing function ran'; END$$")
                .close();
        return c;
    }

    private static int typeOid(PgConnection c, String typeName) {
        try (PgResultStream rs = c.execute("SELECT '" + typeName + "'::regtype::oid")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1).intValue();
        }
    }

    @Test
    void typeLookupsUsePgCatalogOperators() {
        try (PgConnection c = shadowedConnection("shadow_types")) {
            c.execute("CREATE TYPE shadow_mood AS ENUM ('sad', 'ok')").close();
            c.execute("CREATE TYPE shadow_pt AS (x int4, y int4)").close();

            c.resolveType(typeOid(c, "shadow_mood"));
            c.resolveType(typeOid(c, "shadow_pt"));
            List<PgComposite> points = List.of(new PgComposite("shadow_pt", List.of(1, 2)));
            try (PgResultStream rs = c.execute("SELECT array_length($1::shadow_pt[], 1)", List.<Object>of(points))) {
                assertTrue(rs.next(), "expected one row");
                assertEquals(1, rs.currentRow().getInt(1));
            }
        }
    }

    @Test
    void setApplicationNameUsesPgCatalogSetConfig() {
        try (PgConnection c = shadowedConnection("shadow_config")) {
            c.setApplicationName("shadow-test");
            try (PgResultStream rs = c.execute("SHOW application_name")) {
                assertTrue(rs.next(), "expected one row");
                assertEquals("shadow-test", rs.currentRow().getString(1));
            }
        }
    }
}
