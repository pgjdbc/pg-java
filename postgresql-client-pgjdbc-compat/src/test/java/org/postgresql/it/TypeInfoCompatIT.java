package org.postgresql.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import org.junit.jupiter.api.Test;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.Oid;
import org.postgresql.core.TypeInfo;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

/**
 * The {@link TypeInfo} vendor view (mirrors what pgjdbc's {@code SearchPathLookupTest},
 * {@code DatabaseMetaDataCacheTest} and {@code jdbc42/DatabaseMetaDataTest} ask of it): built-in
 * mappings without a round trip, catalog resolution honoring {@code search_path} for everything
 * else, alias canonicalization, and the unsigned-OID conversions.
 */
class TypeInfoCompatIT extends AbstractCompatPostgresIT {

    private static TypeInfo typeInfo(Connection con) throws SQLException {
        return con.unwrap(BaseConnection.class).getTypeInfo();
    }

    @Test
    void reachableThroughEitherVendorInterface() throws SQLException {
        try (Connection con = connect()) {
            assertSame(
                    con.unwrap(BaseConnection.class).getTypeInfo(),
                    con.unwrap(org.postgresql.jdbc.PgConnection.class).getTypeInfo());
        }
    }

    @Test
    void builtInTypesMapBothWays() throws SQLException {
        try (Connection con = connect()) {
            TypeInfo ti = typeInfo(con);
            assertEquals(Oid.INT4, ti.getPGType("int4"));
            assertEquals("int4", ti.getPGType(Oid.INT4));
            assertEquals(Types.INTEGER, ti.getSQLType(Oid.INT4));
            assertEquals(Types.INTEGER, ti.getSQLType("integer"));
            assertEquals(Oid.INT4, ti.getPGArrayElement(Oid.INT4_ARRAY));
            assertEquals(Oid.INT4_ARRAY, ti.getPGArrayType("integer"));
        }
    }

    @Test
    void aliasesCanonicalizeCaseInsensitivelyAndPassThroughUnknowns() throws SQLException {
        try (Connection con = connect()) {
            TypeInfo ti = typeInfo(con);
            assertEquals("bool", ti.getTypeForAlias("boolean"));
            assertEquals("bool", ti.getTypeForAlias("Boolean"));
            assertEquals("bool", ti.getTypeForAlias("Bool"));
            assertEquals("bogus", ti.getTypeForAlias("bogus"));
        }
    }

    /** An unqualified name resolves through search_path, which is PostgreSQL's own rule for it. */
    @Test
    void userTypeResolvesThroughSearchPath() throws SQLException {
        try (Connection con = connect()) {
            try (Statement stmt = con.createStatement()) {
                stmt.execute("DROP SCHEMA IF EXISTS ti_first CASCADE");
                stmt.execute("DROP SCHEMA IF EXISTS ti_second CASCADE");
                stmt.execute("CREATE SCHEMA ti_first");
                stmt.execute("CREATE SCHEMA ti_second");
                stmt.execute("CREATE TABLE ti_first.shadowed (a int)");
                stmt.execute("CREATE TABLE ti_second.shadowed (b text)");
            }
            try {
                TypeInfo ti = typeInfo(con);
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("SET search_path TO ti_second, ti_first");
                }
                assertEquals(expectedOid(con, "ti_second.shadowed"), ti.getPGType("shadowed"));

                // An unresolvable name is an absence, not an error.
                assertEquals(Oid.UNSPECIFIED, ti.getPGType("no_such_type_anywhere"));
            } finally {
                try (Statement stmt = con.createStatement()) {
                    stmt.execute("SET search_path TO public");
                    stmt.execute("DROP SCHEMA ti_first CASCADE");
                    stmt.execute("DROP SCHEMA ti_second CASCADE");
                }
            }
        }
    }

    @Test
    void oidConversionsRoundTripAndRejectOutOfRange() throws SQLException {
        try (Connection con = connect()) {
            TypeInfo ti = typeInfo(con);
            assertEquals(0, ti.longOidToInt(0L));
            assertEquals(0L, ti.intOidToLong(0));
            assertEquals(Integer.MAX_VALUE, ti.longOidToInt(Integer.MAX_VALUE));
            // The top of the unsigned range wraps to a negative int and back.
            assertEquals(Integer.MIN_VALUE, ti.longOidToInt(1L << 31));
            assertEquals(1L << 31, ti.intOidToLong(Integer.MIN_VALUE));
            assertEquals(-1, ti.longOidToInt(0xFFFFFFFFL));
            assertEquals(0xFFFFFFFFL, ti.intOidToLong(-1));

            for (long tooBig : new long[] {-1L, 1L << 32}) {
                PSQLException e = assertThrows(PSQLException.class, () -> ti.longOidToInt(tooBig));
                assertEquals(PSQLState.NUMERIC_VALUE_OUT_OF_RANGE.getState(), e.getSQLState());
            }
        }
    }

    /** An OID no type has is reported as OTHER rather than throwing or hanging on a lookup. */
    @Test
    void unmappedOidReportsOther() throws SQLException {
        try (Connection con = connect()) {
            TypeInfo ti = typeInfo(con);
            assertEquals(Types.OTHER, ti.getSQLType((int) 4294967295L));
            assertNotEquals(Types.OTHER, ti.getSQLType(Oid.TEXT));
        }
    }

    private static int expectedOid(Connection con, String qualifiedName) throws SQLException {
        try (Statement stmt = con.createStatement();
                var rs = stmt.executeQuery("SELECT '" + qualifiedName + "'::regtype::oid")) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
