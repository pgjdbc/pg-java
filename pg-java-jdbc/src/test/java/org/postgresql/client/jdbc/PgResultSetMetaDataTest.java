package org.postgresql.client.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;

/** Unit tests for {@link PgResultSetMetaData} table-identity resolution (C23.16). */
class PgResultSetMetaDataTest {

    @Test
    void tableBackedColumnIsWritableExpressionColumnIsReadOnly() throws SQLException {
        RowMetadata metadata = rowMetadata(new Column("id", 23, -1, 1234, 1), new Column("upper", 25, -1, 0, 0));
        ResultSetMetaData md = new PgResultSetMetaData(metadata, null);

        assertFalse(md.isReadOnly(1));
        assertTrue(md.isWritable(1));

        assertTrue(md.isReadOnly(2));
        assertFalse(md.isWritable(2));
    }

    @Test
    void unwrapsToTheCoreRowMetadata() throws SQLException {
        RowMetadata metadata = rowMetadata(new Column("v", 90210, -1, 0, 0));
        ResultSetMetaData md = new PgResultSetMetaData(metadata, null);
        assertTrue(md.isWrapperFor(RowMetadata.class));
        assertEquals(90210, md.unwrap(RowMetadata.class).columnTypeOid(1));
    }

    @Test
    void unknownOidWithoutARegisteredCodecKeepsTheStaticFallbacks() throws SQLException {
        // 90210 stands in for an extension-type OID no codec is registered for. Detached (null
        // statement) and non-PgStatement cases cannot consult a registry, so the static "unknown"/
        // String fallbacks stay; the codec-backed path is covered end-to-end by HstoreCompatIT.
        RowMetadata metadata = rowMetadata(new Column("v", 90210, -1, 0, 0));
        ResultSetMetaData md = new PgResultSetMetaData(metadata, null);

        assertEquals("unknown", md.getColumnTypeName(1));
        assertEquals(String.class.getName(), md.getColumnClassName(1));
    }

    @Test
    void resolvesSchemaAndTableNamesFromCatalog() throws SQLException {
        RowMetadata metadata = rowMetadata(new Column("id", 23, -1, 1234, 1));
        CatalogStub catalog = new CatalogStub(Map.of(1234, new String[] {"public", "accounts"}));
        ResultSetMetaData md = new PgResultSetMetaData(metadata, catalog.statement());

        assertEquals("public", md.getSchemaName(1));
        assertEquals("accounts", md.getTableName(1));
    }

    @Test
    void cachesResolutionAcrossCalls() throws SQLException {
        RowMetadata metadata = rowMetadata(new Column("id", 23, -1, 1234, 1));
        CatalogStub catalog = new CatalogStub(Map.of(1234, new String[] {"public", "accounts"}));
        ResultSetMetaData md = new PgResultSetMetaData(metadata, catalog.statement());

        md.getTableName(1);
        md.getSchemaName(1);
        md.getTableName(1);

        assertEquals(1, catalog.queries, "table identity should be resolved with a single catalog query");
    }

    @Test
    void expressionColumnAndMissingConnectionReportEmptyNames() throws SQLException {
        RowMetadata metadata = rowMetadata(new Column("upper", 25, -1, 0, 0));
        CatalogStub catalog = new CatalogStub(Map.of());
        ResultSetMetaData md = new PgResultSetMetaData(metadata, catalog.statement());

        // tableOid 0 -> no lookup at all.
        assertEquals("", md.getTableName(1));
        assertEquals("", md.getSchemaName(1));
        assertEquals(0, catalog.queries);

        // No statement at all -> empty, no failure.
        ResultSetMetaData detached = new PgResultSetMetaData(rowMetadata(new Column("id", 23, -1, 1234, 1)), null);
        assertEquals("", detached.getTableName(1));
    }

    @Test
    void unknownTableOidReportsEmptyAndIsNotRequeried() throws SQLException {
        RowMetadata metadata = rowMetadata(new Column("id", 23, -1, 9999, 1));
        CatalogStub catalog = new CatalogStub(Map.of()); // OID not present -> no row
        ResultSetMetaData md = new PgResultSetMetaData(metadata, catalog.statement());

        assertEquals("", md.getTableName(1));
        assertEquals("", md.getTableName(1));
        assertEquals(1, catalog.queries, "a miss should be cached, not re-queried");
    }

    private static RowMetadata rowMetadata(Column... columns) {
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
     * A {@link Statement} that answers the {@code pg_class}/{@code pg_namespace} lookup from a fixed
     * {@code oid -> {schema, table}} map, counting how many queries it serves so caching can be
     * asserted. Built from dynamic proxies so only the few methods used need handling.
     */
    private static final class CatalogStub {
        private final Map<Integer, String[]> tables;
        int queries;

        CatalogStub(Map<Integer, String[]> tables) {
            this.tables = tables;
        }

        Statement statement() {
            return (Statement) Proxy.newProxyInstance(
                    getClass().getClassLoader(), new Class<?>[] {Statement.class}, statementHandler());
        }

        private InvocationHandler statementHandler() {
            return (proxy, method, args) -> switch (method.getName()) {
                case "getConnection" -> connection();
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "CatalogStub.statement";
                default -> defaultValue(method.getReturnType());
            };
        }

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isClosed" -> false;
                        case "prepareStatement" -> preparedStatement();
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }

        private PreparedStatement preparedStatement() {
            int[] boundOid = {0};
            return (PreparedStatement) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {PreparedStatement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setInt" -> {
                            boundOid[0] = (int) args[1];
                            yield null;
                        }
                        case "executeQuery" -> {
                            queries++;
                            yield resultSet(tables.get(boundOid[0]));
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }

        private ResultSet resultSet(String[] row) {
            boolean[] consumed = {false};
            return (ResultSet) Proxy.newProxyInstance(
                    getClass().getClassLoader(),
                    new Class<?>[] {ResultSet.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "next" -> {
                            if (row == null || consumed[0]) {
                                yield false;
                            }
                            consumed[0] = true;
                            yield true;
                        }
                        case "getString" -> row[(int) args[0] - 1];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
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
