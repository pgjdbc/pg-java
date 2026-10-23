package org.postgresql;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import org.junit.jupiter.api.Test;
import org.postgresql.client.core.ColumnMetadata;
import org.postgresql.client.core.RowMetadata;

/**
 * getBaseColumnName caches catalog answers by the (table OID, attnum) pair; two columns whose pairs
 * differ must never share an entry, which tableOid * 31 + attnum did for OID 1/attnum 32 and OID 2/attnum 1.
 */
class BaseColumnNameCacheTest {

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T)
                Proxy.newProxyInstance(BaseColumnNameCacheTest.class.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static ColumnMetadata column(int tableOid, int attnum) {
        return proxy(ColumnMetadata.class, (p, m, a) -> switch (m.getName()) {
            case "tableOid" -> tableOid;
            case "columnAttributeNumber" -> attnum;
            default -> null;
        });
    }

    /** Answers the pg_attribute lookup with a name naming the pair it was asked about. */
    private static Connection catalog() {
        return proxy(Connection.class, (p, m, a) -> {
            if (!m.getName().equals("prepareStatement")) {
                return null;
            }
            int[] bound = new int[2];
            return proxy(PreparedStatement.class, (ps, pm, pa) -> switch (pm.getName()) {
                case "setInt" -> {
                    bound[(Integer) pa[0] - 1] = (Integer) pa[1];
                    yield null;
                }
                case "executeQuery" -> {
                    boolean[] read = {false};
                    yield proxy(ResultSet.class, (r, rm, ra) -> switch (rm.getName()) {
                        case "next" -> !read[0] && (read[0] = true);
                        case "getString" -> "oid" + bound[0] + "_att" + bound[1];
                        default -> null;
                    });
                }
                default -> null;
            });
        });
    }

    @Test
    void pairsThatUsedToCollideGetTheirOwnNames() throws Exception {
        RowMetadata row = proxy(
                RowMetadata.class,
                (p, m, a) ->
                        m.getName().equals("column") ? ((Integer) a[0] == 1 ? column(1, 32) : column(2, 1)) : null);
        ResultSetMetaData delegate = proxy(ResultSetMetaData.class, (p, m, a) -> switch (m.getName()) {
            case "isWrapperFor" -> a[0] == RowMetadata.class;
            case "unwrap" -> row;
            default -> null;
        });
        PGResultSetMetaData md = (PGResultSetMetaData) PgResultSets.wrapMetaData(delegate, catalog(), null);

        assertEquals("oid1_att32", md.getBaseColumnName(1));
        assertEquals("oid2_att1", md.getBaseColumnName(2));
    }
}
