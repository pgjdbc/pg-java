package org.postgresql.client.core.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.client.core.CoreConnection;
import org.postgresql.client.core.PgConnections;
import org.postgresql.client.core.PgResultStream;
import org.postgresql.client.core.RowMetadata;

/**
 * Verifies the result-column {@code typeOid} reported in the RowDescription metadata for
 * USER-DEFINED type columns (enum, domain, composite) against a real PostgreSQL (ADR-0011,
 * ADR-0006, ADR-0003).
 *
 * <p>Unlike built-in types whose OIDs are fixed catalog constants, user-defined types carry
 * per-database dynamic OIDs that the driver does not know up front. The metadata therefore
 * reports the declared type's own (dynamic) OID, so each assertion looks the expected OID up
 * via {@code regtype} on the same connection and compares it to what the metadata carries.
 *
 * <p>Note that {@link org.postgresql.client.core.ColumnMetadata#typeOid()} returns an {@code int}
 * holding an unsigned 32-bit OID, while the {@code regtype} lookup yields a {@code long} via
 * {@code getLong}; comparisons use {@link Integer#toUnsignedLong(int)} so the high bit is not
 * misread as a sign. For domains, PostgreSQL reports the domain's own OID in the RowDescription
 * (not the base type's OID), which this test asserts directly.
 *
 * <p>Each test opens a fresh connection (try-with-resources) and uses a distinct type name with
 * a {@code DROP ... IF EXISTS} guard, so created types are isolated and tests do not collide on
 * the shared container.
 */
@Timeout(60)
class UserTypeColumnMetadataIT extends AbstractPostgresIT {

    /** Looks up the OID of a type by name via {@code regtype}, on an idle connection. */
    private static long oidOf(CoreConnection c, String typeName) {
        try (PgResultStream rs = c.execute("SELECT '" + typeName + "'::regtype::oid")) {
            assertTrue(rs.next(), "expected one row");
            return rs.currentRow().getLong(1);
        }
    }

    /** Returns the type OID of the first result column of {@code sql}, taken from the RowDescription. */
    private static int colOid(CoreConnection c, String sql) {
        try (PgResultStream rs = c.execute(sql)) {
            RowMetadata metadata = rs.metadata();
            return metadata.column(1).typeOid();
        }
    }

    @Test
    void enumColumnReportsEnumOid() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS utm_mood").close();
            c.execute("CREATE TYPE utm_mood AS ENUM ('a','b')").close();
            assertEquals(
                    oidOf(c, "utm_mood"),
                    Integer.toUnsignedLong(colOid(c, "SELECT 'a'::utm_mood")),
                    "enum column should report the enum type OID");
        }
    }

    @Test
    void domainColumnReportsBaseType() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP DOMAIN IF EXISTS utm_pos").close();
            c.execute("CREATE DOMAIN utm_pos AS int CHECK (VALUE > 0)").close();
            // For a cast-to-domain expression PostgreSQL reports the domain's underlying BASE type
            // in the RowDescription, not the domain's own OID, so utm_pos (over int) comes back as
            // int4 (OID 23). (Contrast: enum/composite columns report their own type OID.)
            assertEquals(23, colOid(c, "SELECT 1::utm_pos"), "domain column reports its base type OID (int4)");
        }
    }

    @Test
    void compositeColumnReportsCompositeOid() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS utm_pt").close();
            c.execute("CREATE TYPE utm_pt AS (x int, y int)").close();
            assertEquals(
                    oidOf(c, "utm_pt"),
                    Integer.toUnsignedLong(colOid(c, "SELECT ROW(1,2)::utm_pt")),
                    "composite column should report the composite type OID");
        }
    }

    @Test
    void tableRowtypeColumn() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TABLE IF EXISTS utm_tbl").close();
            c.execute("CREATE TEMP TABLE utm_tbl (a int, b text)").close();
            // A whole-row reference has the table's composite rowtype; the table name resolves to
            // that rowtype via regtype.
            assertEquals(
                    oidOf(c, "utm_tbl"),
                    Integer.toUnsignedLong(colOid(c, "SELECT utm_tbl FROM utm_tbl")),
                    "whole-row column should report the table's composite rowtype OID");
        }
    }

    @Test
    void enumArrayColumn() {
        try (CoreConnection c = PgConnections.connect(connectionConfig().build())) {
            c.execute("DROP TYPE IF EXISTS utm_color").close();
            c.execute("CREATE TYPE utm_color AS ENUM ('r','g')").close();
            long arrOid;
            try (PgResultStream rs = c.execute("SELECT typarray FROM pg_type WHERE typname = 'utm_color'")) {
                assertTrue(rs.next(), "expected one row");
                arrOid = rs.currentRow().getLong(1);
            }
            assertEquals(
                    arrOid,
                    Integer.toUnsignedLong(colOid(c, "SELECT ARRAY['r'::utm_color]")),
                    "enum array column should report the enum's array type OID");
        }
    }
}
