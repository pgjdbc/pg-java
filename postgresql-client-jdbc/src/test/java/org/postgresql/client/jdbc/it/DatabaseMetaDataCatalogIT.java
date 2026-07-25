package org.postgresql.client.jdbc.it;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * End-to-end coverage for the seven hand-written {@code pg_catalog} queries in
 * {@code PgDatabaseMetaData} (N1.18): getTables, getColumns, getPrimaryKeys,
 * getImportedKeys/getExportedKeys, getProcedures, getFunctions, and getUDTs against a real server.
 * All objects carry a unique {@code mdtest_} prefix and every assertion filters by those names, so
 * the other IT classes sharing the container never interfere (and vice versa). The metadata result
 * sets are consumed with plain forward iteration only, so they stay TYPE_FORWARD_ONLY-safe.
 *
 * <p>Version gates mirror what each catalog query itself requires: the key queries use
 * {@code unnest ... WITH ORDINALITY} (9.4+), and getProcedures/getFunctions filter on
 * {@code pg_proc.prokind} (11+, which is also when procedures themselves appeared).
 * getColumns runs ungated: its identity/generated selections are version-branched driver-side.
 */
@Timeout(60)
class DatabaseMetaDataCatalogIT extends AbstractJdbcPostgresIT {

    private static final String PARENT = "mdtest_parent";
    private static final String CHILD = "mdtest_child";
    private static final String PARENT_PK = "mdtest_parent_pk";
    private static final String CHILD_FK = "mdtest_child_parent_fk";
    private static final String FUNCTION = "mdtest_add";
    private static final String PROCEDURE = "mdtest_touch";
    private static final String ENUM_TYPE = "mdtest_mood";
    private static final String COMPOSITE_TYPE = "mdtest_pair";

    @BeforeAll
    static void createSchemaObjects() throws Exception {
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            // Drop-first so a rerun against a still-warm container starts clean.
            ddl.execute("DROP TABLE IF EXISTS " + CHILD);
            ddl.execute("DROP TABLE IF EXISTS " + PARENT);
            ddl.execute("DROP FUNCTION IF EXISTS " + FUNCTION + "(int, int)");
            ddl.execute("DROP TYPE IF EXISTS " + ENUM_TYPE);
            ddl.execute("DROP TYPE IF EXISTS " + COMPOSITE_TYPE);
            ddl.execute("CREATE TABLE " + PARENT + " ("
                    + "id int4 NOT NULL, "
                    + "name varchar(20) NOT NULL, "
                    + "price numeric(10,2), "
                    + "qty int4 DEFAULT 7, "
                    + "CONSTRAINT " + PARENT_PK + " PRIMARY KEY (id))");
            ddl.execute("CREATE TABLE " + CHILD + " ("
                    + "id int4 NOT NULL, "
                    + "parent_id int4 NOT NULL, "
                    + "CONSTRAINT mdtest_child_pk PRIMARY KEY (id), "
                    + "CONSTRAINT " + CHILD_FK + " FOREIGN KEY (parent_id) REFERENCES " + PARENT + " (id))");
            ddl.execute("CREATE FUNCTION " + FUNCTION + "(int, int) RETURNS int AS 'SELECT $1 + $2' LANGUAGE sql");
            if (conn.getMetaData().getDatabaseMajorVersion() >= 11) {
                // CREATE/DROP PROCEDURE are 11+ syntax, so even the drop must sit behind the gate.
                ddl.execute("DROP PROCEDURE IF EXISTS " + PROCEDURE + "(int)");
                ddl.execute("CREATE PROCEDURE " + PROCEDURE + "(int) LANGUAGE sql AS 'SELECT $1'");
            }
            ddl.execute("CREATE TYPE " + ENUM_TYPE + " AS ENUM ('sad', 'ok', 'happy')");
            ddl.execute("CREATE TYPE " + COMPOSITE_TYPE + " AS (a int4, b text)");
        }
    }

    @Test
    void getTablesFindsBothTablesAndHonorsThePattern() throws Exception {
        try (Connection conn = connect()) {
            DatabaseMetaData md = conn.getMetaData();
            try (ResultSet rs = md.getTables(null, "public", "mdtest%", null)) {
                Map<String, Object> parent = soleRowMatching(rs, "TABLE_NAME", PARENT);
                assertEquals("TABLE", parent.get("TABLE_TYPE"));
                assertEquals("public", parent.get("TABLE_SCHEM"));
                assertNotNull(parent.get("TABLE_CAT"), "TABLE_CAT should carry the connected database");
            }
            try (ResultSet rs = md.getTables(null, "public", "mdtest%", null)) {
                Map<String, Object> child = soleRowMatching(rs, "TABLE_NAME", CHILD);
                assertEquals("TABLE", child.get("TABLE_TYPE"));
                assertEquals("public", child.get("TABLE_SCHEM"));
            }
            // A narrower pattern filters: the child matches, the parent must not.
            try (ResultSet rs = md.getTables(null, "public", CHILD, null)) {
                boolean sawChild = false;
                while (rs.next()) {
                    assertFalse(PARENT.equals(rs.getString("TABLE_NAME")), "pattern " + CHILD + " matched " + PARENT);
                    sawChild |= CHILD.equals(rs.getString("TABLE_NAME"));
                }
                assertTrue(sawChild, "expected " + CHILD + " for pattern " + CHILD);
            }
            // A types filter that excludes plain tables must drop both.
            try (ResultSet rs = md.getTables(null, "public", "mdtest%", new String[] {"VIEW"})) {
                assertTrue(rowsMatching(rs, "TABLE_NAME", PARENT).isEmpty(), "types={VIEW} must exclude a TABLE");
            }
        }
    }

    @Test
    void getColumnsDescribesTypesSizesNullabilityAndDefaults() throws Exception {
        // No version gate: the identity/generated selections are version-branched in the
        // driver, so this must pass on every supported server.
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getColumns(null, "public", PARENT, null)) {
            List<Map<String, Object>> columns = rowsMatching(rs, "TABLE_NAME", PARENT);
            assertEquals(4, columns.size(), "expected the four " + PARENT + " columns");
            for (int i = 0; i < columns.size(); i++) {
                assertEquals(i + 1, intOf(columns.get(i), "ORDINAL_POSITION"), "ordinal positions must ascend from 1");
            }

            Map<String, Object> id = columns.get(0);
            assertEquals("id", id.get("COLUMN_NAME"));
            assertEquals(Types.INTEGER, intOf(id, "DATA_TYPE"));
            // TYPE_NAME is pg_type.typname (pgjdbc parity), not the format_type spelling.
            assertEquals("int4", id.get("TYPE_NAME"));
            assertEquals(DatabaseMetaData.columnNoNulls, intOf(id, "NULLABLE"));
            assertEquals("NO", id.get("IS_NULLABLE"));

            Map<String, Object> name = columns.get(1);
            assertEquals("name", name.get("COLUMN_NAME"));
            assertEquals(Types.VARCHAR, intOf(name, "DATA_TYPE"));
            assertEquals("varchar", name.get("TYPE_NAME"));
            assertEquals(20, intOf(name, "COLUMN_SIZE"));
            assertEquals(DatabaseMetaData.columnNoNulls, intOf(name, "NULLABLE"));
            assertEquals("NO", name.get("IS_NULLABLE"));

            Map<String, Object> price = columns.get(2);
            assertEquals("price", price.get("COLUMN_NAME"));
            assertEquals(Types.NUMERIC, intOf(price, "DATA_TYPE"));
            assertEquals("numeric", price.get("TYPE_NAME"));
            assertEquals(10, intOf(price, "COLUMN_SIZE"));
            assertEquals(2, intOf(price, "DECIMAL_DIGITS"));
            assertEquals(DatabaseMetaData.columnNullable, intOf(price, "NULLABLE"));
            assertEquals("YES", price.get("IS_NULLABLE"));

            Map<String, Object> qty = columns.get(3);
            assertEquals("qty", qty.get("COLUMN_NAME"));
            assertEquals("7", qty.get("COLUMN_DEF"));
        }
    }

    @Test
    void getPrimaryKeysReturnsThePkColumn() throws Exception {
        assumeServerAtLeast("getPrimaryKeys (unnest WITH ORDINALITY)", 9, 4);
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getPrimaryKeys(null, "public", PARENT)) {
            Map<String, Object> pk = soleRowMatching(rs, "TABLE_NAME", PARENT);
            assertEquals("public", pk.get("TABLE_SCHEM"));
            assertEquals("id", pk.get("COLUMN_NAME"));
            assertEquals(1, intOf(pk, "KEY_SEQ"));
            assertEquals(PARENT_PK, pk.get("PK_NAME"));
        }
    }

    @Test
    void getImportedKeysOnTheChildNamesTheParent() throws Exception {
        assumeServerAtLeast("getImportedKeys (unnest WITH ORDINALITY)", 9, 4);
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getImportedKeys(null, "public", CHILD)) {
            Map<String, Object> fk = soleRowMatching(rs, "FKTABLE_NAME", CHILD);
            assertForeignKeyRow(fk);
        }
    }

    @Test
    void getExportedKeysOnTheParentMirrorsTheImportedRow() throws Exception {
        assumeServerAtLeast("getExportedKeys (unnest WITH ORDINALITY)", 9, 4);
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getExportedKeys(null, "public", PARENT)) {
            Map<String, Object> fk = soleRowMatching(rs, "FKTABLE_NAME", CHILD);
            assertForeignKeyRow(fk);
        }
    }

    private static void assertForeignKeyRow(Map<String, Object> fk) {
        assertEquals(PARENT, fk.get("PKTABLE_NAME"));
        assertEquals("id", fk.get("PKCOLUMN_NAME"));
        assertEquals(CHILD, fk.get("FKTABLE_NAME"));
        assertEquals("parent_id", fk.get("FKCOLUMN_NAME"));
        assertEquals(1, intOf(fk, "KEY_SEQ"));
        assertEquals(CHILD_FK, fk.get("FK_NAME"));
        assertEquals(PARENT_PK, fk.get("PK_NAME"));
        assertEquals(DatabaseMetaData.importedKeyNoAction, intOf(fk, "UPDATE_RULE"));
        assertEquals(DatabaseMetaData.importedKeyNoAction, intOf(fk, "DELETE_RULE"));
    }

    @Test
    void getFunctionsFindsTheFunctionButNotTheProcedure() throws Exception {
        assumeServerAtLeast("getFunctions (pg_proc.prokind)", 11, 0);
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getFunctions(null, "public", "mdtest%")) {
            List<Map<String, Object>> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rowOf(rs));
                assertFalse(
                        PROCEDURE.equals(rs.getString("FUNCTION_NAME")), "a procedure must not appear in getFunctions");
            }
            Map<String, Object> function = sole(rows, "FUNCTION_NAME", FUNCTION);
            assertEquals("public", function.get("FUNCTION_SCHEM"));
            assertEquals(DatabaseMetaData.functionNoTable, intOf(function, "FUNCTION_TYPE"));
            String specific = (String) function.get("SPECIFIC_NAME");
            assertTrue(
                    specific != null && specific.startsWith(FUNCTION + "_"),
                    "SPECIFIC_NAME should be name_oid: " + specific);
        }
    }

    @Test
    void getProceduresFindsTheProcedureButNotTheFunction() throws Exception {
        assumeServerAtLeast("procedures", 11, 0);
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getProcedures(null, "public", "mdtest%")) {
            List<Map<String, Object>> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(rowOf(rs));
                assertFalse(
                        FUNCTION.equals(rs.getString("PROCEDURE_NAME")), "a function must not appear in getProcedures");
            }
            Map<String, Object> procedure = sole(rows, "PROCEDURE_NAME", PROCEDURE);
            assertEquals("public", procedure.get("PROCEDURE_SCHEM"));
            assertEquals(DatabaseMetaData.procedureResultUnknown, intOf(procedure, "PROCEDURE_TYPE"));
            String specific = (String) procedure.get("SPECIFIC_NAME");
            assertTrue(
                    specific != null && specific.startsWith(PROCEDURE + "_"),
                    "SPECIFIC_NAME should be name_oid: " + specific);
        }
    }

    @Test
    void getUdtsReportsTheEnumAndTheCompositeType() throws Exception {
        try (Connection conn = connect()) {
            DatabaseMetaData md = conn.getMetaData();
            try (ResultSet rs = md.getUDTs(null, "public", "mdtest%", null)) {
                Map<String, Object> mood = soleRowMatching(rs, "TYPE_NAME", ENUM_TYPE);
                assertEquals(Types.VARCHAR, intOf(mood, "DATA_TYPE"));
                assertEquals(String.class.getName(), mood.get("CLASS_NAME"));
                assertEquals("public", mood.get("TYPE_SCHEM"));
            }
            try (ResultSet rs = md.getUDTs(null, "public", "mdtest%", null)) {
                Map<String, Object> pair = soleRowMatching(rs, "TYPE_NAME", COMPOSITE_TYPE);
                assertEquals(Types.STRUCT, intOf(pair, "DATA_TYPE"));
                assertEquals(java.sql.Struct.class.getName(), pair.get("CLASS_NAME"));
                assertEquals("public", pair.get("TYPE_SCHEM"));
            }
            // The types[] filter is applied client-side: STRUCT keeps the composite, drops the enum.
            try (ResultSet rs = md.getUDTs(null, "public", "mdtest%", new int[] {Types.STRUCT})) {
                boolean sawComposite = false;
                while (rs.next()) {
                    assertFalse(
                            ENUM_TYPE.equals(rs.getString("TYPE_NAME")), "types={STRUCT} must exclude the enum type");
                    sawComposite |= COMPOSITE_TYPE.equals(rs.getString("TYPE_NAME"));
                }
                assertTrue(sawComposite, "types={STRUCT} must keep " + COMPOSITE_TYPE);
            }
        }
    }

    // -- Row-scanning helpers (forward-only iteration keeps the result sets TYPE_FORWARD_ONLY-safe). --

    /** Captures the current row as a column-label-to-value map. */
    private static Map<String, Object> rowOf(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            row.put(md.getColumnLabel(i), rs.getObject(i));
        }
        return row;
    }

    /** Drains {@code rs} forward-only, keeping the rows whose {@code nameColumn} equals {@code name}. */
    private static List<Map<String, Object>> rowsMatching(ResultSet rs, String nameColumn, String name)
            throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        while (rs.next()) {
            if (name.equals(rs.getString(nameColumn))) {
                rows.add(rowOf(rs));
            }
        }
        return rows;
    }

    /** Like {@link #rowsMatching} but asserts exactly one row matched, and returns it. */
    private static Map<String, Object> soleRowMatching(ResultSet rs, String nameColumn, String name)
            throws SQLException {
        return sole(rowsMatching(rs, nameColumn, name), nameColumn, name);
    }

    private static Map<String, Object> sole(List<Map<String, Object>> rows, String nameColumn, String name) {
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (name.equals(row.get(nameColumn))) {
                matches.add(row);
            }
        }
        assertEquals(1, matches.size(), "expected exactly one row with " + nameColumn + "=" + name + ": " + matches);
        return matches.get(0);
    }

    /** Reads a numeric metadata column (Integer or Short depending on the JDBC contract) as int. */
    @Test
    void getIndexInfoReportsDirectionFilterAndRemarks() throws Exception {
        try (Connection conn = connect();
                Statement ddl = conn.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS mdtest_ix");
            ddl.execute("CREATE TABLE mdtest_ix (id int4, name text)");
            ddl.execute("CREATE INDEX mdtest_ix_ad ON mdtest_ix (id ASC, name DESC)");
            ddl.execute("CREATE INDEX mdtest_ix_part ON mdtest_ix (name) WHERE id > 5");
            ddl.execute("COMMENT ON INDEX mdtest_ix_part IS 'partial index'");
            java.util.Map<String, String[]> byIndexAndOrd = new java.util.HashMap<>();
            try (ResultSet rs = conn.getMetaData().getIndexInfo(null, null, "mdtest_ix", false, false)) {
                while (rs.next()) {
                    byIndexAndOrd.put(rs.getString("INDEX_NAME") + "#" + rs.getInt("ORDINAL_POSITION"), new String[] {
                        rs.getString("COLUMN_NAME"),
                        rs.getString("ASC_OR_DESC"),
                        rs.getString("FILTER_CONDITION"),
                        rs.getString("REMARKS")
                    });
                }
            }
            assertArrayEquals(new String[] {"id", "A", null, null}, byIndexAndOrd.get("mdtest_ix_ad#1"));
            assertArrayEquals(new String[] {"name", "D", null, null}, byIndexAndOrd.get("mdtest_ix_ad#2"));
            assertArrayEquals(
                    new String[] {"name", "A", "(id > 5)", "partial index"}, byIndexAndOrd.get("mdtest_ix_part#1"));
            ddl.execute("DROP TABLE mdtest_ix");
        }
    }

    @Test
    void getTypeInfoIsOrderedAndCoversTheBaseTypes() throws Exception { // analysis-005 F5, N4.7
        try (Connection conn = connect();
                ResultSet rs = conn.getMetaData().getTypeInfo()) {
            int previous = Integer.MIN_VALUE;
            java.util.Set<String> names = new java.util.HashSet<>();
            while (rs.next()) {
                int dataType = rs.getInt("DATA_TYPE");
                assertTrue(dataType >= previous, "getTypeInfo must be ordered by DATA_TYPE");
                previous = dataType;
                names.add(rs.getString("TYPE_NAME"));
            }
            // A representative slice of the catalog-backed base types (pgjdbc-suite types()).
            assertTrue(
                    names.containsAll(java.util.List.of(
                            "bool", "int4", "numeric", "point", "tsvector", "interval", "varbit", "inet")),
                    "missing base types in " + names.size() + " rows");
        }
    }

    private static int intOf(Map<String, Object> row, String column) {
        Object value = row.get(column);
        assertNotNull(value, column + " must not be null in " + row);
        return ((Number) value).intValue();
    }
}
