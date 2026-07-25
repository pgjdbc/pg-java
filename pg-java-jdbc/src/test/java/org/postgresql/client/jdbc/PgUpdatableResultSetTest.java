package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;

/**
 * Integration-style unit tests for updatable result sets (C23.16). A recording fake connection
 * serves the {@code pg_catalog} lookups and captures the DML the result set executes, so the
 * generated SQL and bound parameters can be asserted without a live database.
 */
class PgUpdatableResultSetTest {

    private static final int ACCOUNTS_OID = 1234;

    @Test
    void updateRowIssuesParameterizedUpdateAndReflectsLocally() throws SQLException {
        FakeDb db = accountsDb();
        PgResultSet rs = updatableAccounts(db, row(1, "Alice"));

        assertTrue(rs.next());
        rs.updateString(2, "Bob");
        rs.updateRow();

        assertEquals("UPDATE \"public\".\"accounts\" SET \"name\" = ? WHERE \"id\" = ?", db.dmlSql);
        assertEquals(List.of("Bob", 1), db.dmlParams);
        assertEquals("Bob", rs.getString(2), "the buffered row should reflect the update");
        assertTrue(rs.rowUpdated());
    }

    @Test
    void deleteRowIssuesParameterizedDeleteAndRemovesRow() throws SQLException {
        FakeDb db = accountsDb();
        PgResultSet rs = updatableAccounts(db, row(1, "Alice"), row(2, "Bob"));

        assertTrue(rs.next());
        rs.deleteRow();

        assertEquals("DELETE FROM \"public\".\"accounts\" WHERE \"id\" = ?", db.dmlSql);
        assertEquals(List.of(1), db.dmlParams);
        assertTrue(rs.rowDeleted());
        // The deleted row is gone; the next row is still reachable.
        assertTrue(rs.next());
        assertEquals(2, rs.getInt(1));
    }

    @Test
    void insertRowIssuesParameterizedInsert() throws SQLException {
        FakeDb db = accountsDb();
        PgResultSet rs = updatableAccounts(db, row(1, "Alice"));

        rs.moveToInsertRow();
        rs.updateInt(1, 7);
        rs.updateString(2, "Carol");
        rs.insertRow();

        assertEquals("INSERT INTO \"public\".\"accounts\" (\"id\", \"name\") VALUES (?, ?)", db.dmlSql);
        assertEquals(List.of(7, "Carol"), db.dmlParams);
        assertTrue(rs.rowInserted());
    }

    @Test
    void cancelRowUpdatesDiscardsPendingEdits() throws SQLException {
        FakeDb db = accountsDb();
        PgResultSet rs = updatableAccounts(db, row(1, "Alice"));

        assertTrue(rs.next());
        rs.updateString(2, "Bob");
        rs.cancelRowUpdates();
        rs.updateRow(); // nothing pending -> no DML

        assertEquals(0, db.dmlExecutes);
        assertEquals("Alice", rs.getString(2));
    }

    @Test
    void refreshRowIsHonestlyUnsupported() throws SQLException { // N1.21: no silent stale no-op
        FakeDb db = accountsDb();
        PgResultSet rs = updatableAccounts(db, row(1, "Alice"));

        assertTrue(rs.next());
        assertThrows(java.sql.SQLFeatureNotSupportedException.class, rs::refreshRow);
    }

    @Test
    void readOnlyResultSetRejectsUpdates() throws SQLException {
        FakeDb db = accountsDb();
        PgResultSet rs = new PgResultSet(
                db.statement(),
                new MaterializedResultStream(accountsMetadata(), rows(row(1, "Alice"))),
                ResultSet.TYPE_SCROLL_INSENSITIVE,
                ResultSet.CONCUR_READ_ONLY);

        assertTrue(rs.next());
        assertThrows(SQLException.class, () -> rs.updateString(2, "Bob"));
    }

    @Test
    void multiTableResultSetIsNotUpdatable() throws SQLException {
        FakeDb db = accountsDb();
        RowMetadata metadata =
                metadata(new Column("id", 23, -1, ACCOUNTS_OID, 1), new Column("other", 23, -1, 5678, 1));
        PgResultSet rs = new PgResultSet(
                db.statement(),
                new MaterializedResultStream(metadata, rows(row(1, 2))),
                ResultSet.TYPE_SCROLL_INSENSITIVE,
                ResultSet.CONCUR_UPDATABLE);

        assertTrue(rs.next());
        assertThrows(SQLException.class, () -> rs.updateInt(1, 9));
    }

    @Test
    void tableWithoutPrimaryKeyIsNotUpdatable() throws SQLException {
        FakeDb db = new FakeDb(
                Map.of(ACCOUNTS_OID, new String[] {"public", "accounts"}),
                Map.of(ACCOUNTS_OID, List.of(new Object[] {1, "id", false}, new Object[] {2, "name", false})));
        PgResultSet rs = updatableAccounts(db, row(1, "Alice"));

        assertTrue(rs.next());
        assertThrows(SQLException.class, () -> {
            rs.updateString(2, "Bob");
            rs.updateRow();
        });
    }

    // -- Fixtures. --

    private static FakeDb accountsDb() {
        return new FakeDb(
                Map.of(ACCOUNTS_OID, new String[] {"public", "accounts"}),
                Map.of(ACCOUNTS_OID, List.of(new Object[] {1, "id", true}, new Object[] {2, "name", false})));
    }

    private static RowMetadata accountsMetadata() {
        return metadata(new Column("id", 23, -1, ACCOUNTS_OID, 1), new Column("name", 25, -1, ACCOUNTS_OID, 2));
    }

    private static PgResultSet updatableAccounts(FakeDb db, Object[]... rows) {
        return new PgResultSet(
                db.statement(),
                new MaterializedResultStream(accountsMetadata(), rows(rows)),
                ResultSet.TYPE_SCROLL_INSENSITIVE,
                ResultSet.CONCUR_UPDATABLE);
    }

    private static Object[] row(Object... values) {
        return values;
    }

    private static List<Object[]> rows(Object[]... rows) {
        return new ArrayList<>(List.of(rows));
    }

    private static RowMetadata metadata(Column... columns) {
        List<ColumnMetadata> list = List.of(columns);
        return new RowMetadata() {
            @Override
            public int columnCount() {
                return list.size();
            }

            @Override
            public ColumnMetadata column(int columnIndex) {
                return list.get(columnIndex - 1);
            }

            @Override
            public List<ColumnMetadata> columns() {
                return list;
            }

            @Override
            public int indexOf(String columnName) {
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).name().equalsIgnoreCase(columnName)) {
                        return i + 1;
                    }
                }
                return -1;
            }
        };
    }

    private record Column(String name, int typeOid, int typeModifier, int tableOid, int columnAttributeNumber)
            implements ColumnMetadata {}

    /**
     * A fake {@link Connection} (behind a {@link Statement}) that answers the table-name and
     * column/primary-key catalog lookups from fixed maps and captures the last DML executed.
     */
    private static final class FakeDb {
        private final Map<Integer, String[]> tableByOid;
        private final Map<Integer, List<Object[]>> columnsByOid;
        String dmlSql;
        List<Object> dmlParams;
        int dmlExecutes;

        FakeDb(Map<Integer, String[]> tableByOid, Map<Integer, List<Object[]>> columnsByOid) {
            this.tableByOid = tableByOid;
            this.columnsByOid = columnsByOid;
        }

        Statement statement() {
            return (Statement) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {Statement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getConnection" -> connection();
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isClosed" -> false;
                        case "prepareStatement" -> preparedStatement((String) args[0]);
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }

        private PreparedStatement preparedStatement(String sql) {
            List<Object> params = new ArrayList<>();
            InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
                case "setInt", "setObject", "setString", "setLong", "setBoolean" -> {
                    int index = (int) args[0];
                    while (params.size() < index) {
                        params.add(null);
                    }
                    params.set(index - 1, args[1]);
                    yield null;
                }
                case "executeQuery" -> catalogResult(sql, params);
                case "executeUpdate" -> {
                    dmlSql = sql;
                    dmlParams = List.copyOf(params);
                    dmlExecutes++;
                    yield 1;
                }
                case "close" -> null;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> defaultValue(method.getReturnType());
            };
            return (PreparedStatement) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[] {PreparedStatement.class}, handler);
        }

        private ResultSet catalogResult(String sql, List<Object> params) {
            int oid = (int) params.get(0);
            if (sql.contains("pg_class")) {
                String[] table = tableByOid.get(oid);
                return rowSet(
                        table == null ? List.<Object[]>of() : List.<Object[]>of(new Object[] {table[0], table[1]}));
            }
            return rowSet(columnsByOid.getOrDefault(oid, List.of()));
        }

        private ResultSet rowSet(List<Object[]> rows) {
            int[] cursor = {-1};
            InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
                case "next" -> {
                    cursor[0]++;
                    yield cursor[0] < rows.size();
                }
                case "getInt" -> (int) rows.get(cursor[0])[(int) args[0] - 1];
                case "getString" -> (String) rows.get(cursor[0])[(int) args[0] - 1];
                case "getBoolean" -> (boolean) rows.get(cursor[0])[(int) args[0] - 1];
                case "close" -> null;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> defaultValue(method.getReturnType());
            };
            return (ResultSet)
                    Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) {
                return null;
            }
            if (type == boolean.class) {
                return false;
            }
            if (type == long.class) {
                return 0L;
            }
            if (type == void.class) {
                return null;
            }
            return 0;
        }
    }
}
